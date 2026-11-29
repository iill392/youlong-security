package com.youlong.hd.gen10;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

/**
 * Gen-10 签名引擎（第 2 层，权重 0.90）。
 *
 * <p>四层递进匹配，复杂度从 O(1) 到 O(n·m) 逐层升级，前置层命中即短路：
 * <ol>
 *   <li><b>布隆预过滤</b>：64 位双哈希 bitset，O(1) 排除绝大多数无辜样本，
 *       避免对每个样本做全表 token 扫描（老版 VirusDb 的致命性能瓶颈）。</li>
 *   <li><b>精确哈希黑名单</b>：sha256 → 家族描述，命中即 MALICIOUS（置信度 1.0）。</li>
 *   <li><b>签名信誉库</b>：证书指纹 → 发行者信誉评级（抓「换包名重打包」）。</li>
 *   <li><b>通配特征</b>：token 支持 {@code *} 通配（如 {@code com.bank.*.verify}），
 *       命中产出对应严重度信号。</li>
 * </ol>
 *
 * <p>线程安全：黑名单/信誉库用 ConcurrentHashMap，规则列表用 CopyOnWrite 语义，
 * 运行时支持热更新（特征库增量下发后 addAll 即生效）。
 */
public final class SignatureEngine {

    /** 引擎在融合公式中的固定权重（哈希级证据最重）。 */
    public static final float ENGINE_WEIGHT = 0.90f;

    private final ConcurrentHashMap<String, String> hashBlacklist = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Gen10Verdict> signerReputation = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Boolean> allowlist = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<TokenRule> tokenRules = new CopyOnWriteArrayList<>();

    /** 布隆预过滤：只对「注册过特征的哈希」做精确查询，负样本 O(1) 出局。 */
    private final BloomPrefilter prefilter = new BloomPrefilter(1 << 20, 3);

    /** 通配 token 规则：pattern 支持 * 通配，命中给对应严重度。 */
    public static final class TokenRule {
        final String id;
        final Pattern pattern;
        final Gen10Verdict severity;
        final String label;

        public TokenRule(String id, String wildcard, Gen10Verdict severity, String label) {
            if (id == null || id.isEmpty()) {
                throw new IllegalArgumentException("规则 id 不能为空");
            }
            this.id = id;
            this.severity = severity;
            this.label = label == null ? "" : label;
            // 通配符 → 正则：* 匹配任意字符序列，其余按字面量
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < wildcard.length(); i++) {
                char c = wildcard.charAt(i);
                if (c == '*') {
                    sb.append(".*");
                } else {
                    sb.append(Pattern.quote(String.valueOf(c)));
                }
            }
            this.pattern = Pattern.compile(sb.toString(), Pattern.CASE_INSENSITIVE);
        }
    }

    /** 注册哈希黑名单（精确匹配，命中即恶意）。 */
    public void addHashBlacklist(String sha256, String family) {
        String normalized = sha256 == null ? "" : sha256.toLowerCase(Locale.ROOT).trim();
        if (normalized.length() != 64) {
            throw new IllegalArgumentException("非法 sha256：" + sha256);
        }
        hashBlacklist.put(normalized, family == null ? "unknown" : family);
        prefilter.add(normalized);
    }

    /** 批量注册（特征库增量下发入口）。 */
    public void addHashBlacklist(Map<String, String> entries) {
        for (Map.Entry<String, String> e : entries.entrySet()) {
            addHashBlacklist(e.getKey(), e.getValue());
        }
    }

    /** 注册签名信誉：证书指纹 → 评级。 */
    public void addSignerReputation(String signerSha256, Gen10Verdict verdict) {
        String normalized = signerSha256 == null ? "" : signerSha256.toLowerCase(Locale.ROOT).trim();
        if (normalized.length() != 64) {
            throw new IllegalArgumentException("非法 signer sha256：" + signerSha256);
        }
        signerReputation.put(normalized, verdict);
    }

    /** 注册通配 token 规则。 */
    public void addTokenRule(TokenRule rule) {
        tokenRules.add(rule);
    }

    /**
     * 注册白名单（哈希或证书指纹均可）。
     * 命中产出置信度 1.0 的 CLEAN 正向证据 —— CLEAN 裁决的唯一合法来源：
     * 「有白名单正向证据」才叫安全，「没查到威胁」只是未知。
     */
    public void addAllowlist(String sha256) {
        String normalized = sha256 == null ? "" : sha256.toLowerCase(Locale.ROOT).trim();
        if (normalized.length() != 64) {
            throw new IllegalArgumentException("非法白名单键：" + sha256);
        }
        allowlist.put(normalized, Boolean.TRUE);
        prefilter.add(normalized);
    }

    public void clear() {
        hashBlacklist.clear();
        signerReputation.clear();
        allowlist.clear();
        tokenRules.clear();
    }

    public int hashBlacklistSize() {
        return hashBlacklist.size();
    }

    public int tokenRuleCount() {
        return tokenRules.size();
    }

    /**
     * 执行签名引擎检测。返回信号列表（可能为空 = 无命中）。
     * 布隆预过滤未命中的样本跳过哈希精确查询（性能关键路径）。
     */
    public List<Gen10Signal> check(Gen10Subject subject) {
        List<Gen10Signal> hits = new ArrayList<>();

        // Layer 2：精确哈希黑名单（布隆预过滤 + HashMap 精确确认）
        String sha = subject.sha256().toLowerCase(Locale.ROOT);
        if (prefilter.mightContain(sha)) {
            String family = hashBlacklist.get(sha);
            if (family != null) {
                hits.add(new Gen10Signal(
                        "blacklist:sha256",
                        Gen10Verdict.MALICIOUS,
                        1.0f,
                        1.0f,
                        "命中恶意样本哈希黑名单：" + family,
                        "sha256=" + sha + ";family=" + family));
            }
        }

        // Layer 2b：白名单正向证据（CLEAN 裁决唯一合法来源）
        if (allowlist.containsKey(sha)) {
            hits.add(new Gen10Signal(
                    "allowlist:sha256",
                    Gen10Verdict.CLEAN,
                    1.0f,
                    1.0f,
                    "命中可信白名单（哈希）",
                    "sha256=" + sha));
        }
        String signerKey = subject.signerSha256() == null
                ? "" : subject.signerSha256().toLowerCase(Locale.ROOT);
        if (!signerKey.isEmpty() && allowlist.containsKey(signerKey)) {
            hits.add(new Gen10Signal(
                    "allowlist:signer",
                    Gen10Verdict.CLEAN,
                    1.0f,
                    1.0f,
                    "命中可信白名单（证书指纹）",
                    "signer=" + signerKey));
        }

        // Layer 3：签名信誉（重打包检测的锚点）
        String signer = subject.signerSha256();
        if (signer != null && !signer.isEmpty()) {
            Gen10Verdict reputation = signerReputation.get(signer.toLowerCase(Locale.ROOT));
            if (reputation != null && reputation.severityWeight() > 0) {
                hits.add(new Gen10Signal(
                        "reputation:signer",
                        reputation,
                        0.9f,
                        0.85f,
                        "签名证书信誉异常：" + reputation,
                        "signer=" + signer));
            }
        }

        // Layer 4：通配 token（仅对可疑样本做，规则数可控）
        if (!tokenRules.isEmpty() && !subject.embeddedTokens().isEmpty()) {
            StringBuilder corpus = new StringBuilder();
            for (String token : subject.embeddedTokens()) {
                corpus.append(token).append('\n');
            }
            String text = corpus.toString();
            for (TokenRule rule : tokenRules) {
                if (rule.pattern.matcher(text).find()) {
                    hits.add(new Gen10Signal(
                            "token:" + rule.id,
                            rule.severity,
                            0.7f,
                            rule.severity == Gen10Verdict.MALICIOUS ? 0.9f : 0.55f,
                            rule.label,
                            "rule=" + rule.id));
                }
            }
        }

        return hits;
    }

    /**
     * 轻量布隆过滤器：m 位 + k 个哈希（此处用 String.hashCode 扰动模拟多哈希）。
     * 容忍假阳性（后续精确查询兜底），绝不假阴性 —— 保证黑名单命中不漏报。
     */
    static final class BloomPrefilter {
        private final long[] bits;
        private final int k;
        private final int mask;

        BloomPrefilter(int expectedBitsPow2, int k) {
            int size = Integer.highestOneBit(Math.max(1024, expectedBitsPow2) - 1) << 1;
            this.bits = new long[size >>> 6];
            this.k = k;
            this.mask = size - 1;
        }

        void add(String value) {
            int h = murmur(value);
            for (int i = 0; i < k; i++) {
                int bit = (h + i * 0x9E3779B9) & mask;
                bits[bit >>> 6] |= 1L << (bit & 63);
            }
        }

        boolean mightContain(String value) {
            int h = murmur(value);
            for (int i = 0; i < k; i++) {
                int bit = (h + i * 0x9E3779B9) & mask;
                if ((bits[bit >>> 6] & (1L << (bit & 63))) == 0L) {
                    return false;
                }
            }
            return true;
        }

        /** MurmurHash3 风格扰动（无需加密强度，只需分布均匀）。 */
        private static int murmur(String value) {
            int h = value.hashCode();
            h ^= h >>> 16;
            h *= 0x85EBCA6B;
            h ^= h >>> 13;
            h *= 0xC2B2AE35;
            h ^= h >>> 16;
            return h;
        }
    }
}
