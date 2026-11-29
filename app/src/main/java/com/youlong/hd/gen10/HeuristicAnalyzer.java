package com.youlong.hd.gen10;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Gen-10 启发式分析器（第 3 层，权重 0.80）。
 *
 * <p>纯 JVM 静态特征加权规则，全部基于 {@link Gen10Subject} 已提取的特征，
 * 不做任何 IO / APK 解析。规则命中产出带可信度的信号：
 * <ul>
 *   <li>{@code perm-combo}：短信+无障碍+悬浮窗三件套 → 高危（常见银行木马行为前提）。</li>
 *   <li>{@code unsigned-apk}：APK 无有效签名 → 可疑（重打包特征）。</li>
 *   <li>{@code dex-explosion}：DEX 数量异常 → 可疑（多 DEX 拼接绕过特征）。</li>
 *   <li>{@code mimic-popular}：包名仿冒热门应用 → 可疑/恶意（钓鱼）。</li>
 *   <li>{@code oversized-anon}：超大匿名 APK → 可疑。</li>
 *   <li>{@code token-entropy}：高熵嵌入 token → 可疑（加壳/加密载荷）。</li>
 * </ul>
 *
 * <p>线程安全：无可变状态。
 */
public final class HeuristicAnalyzer {

    /** 引擎在融合公式中的固定权重。 */
    public static final float ENGINE_WEIGHT = 0.80f;

    /** 高危权限三件套的判定阈值：命中 ≥2 个即产出高危信号。 */
    private static final Set<String> HIGH_RISK_PERMISSIONS = Set.of(
            "android.permission.SEND_SMS",
            "android.permission.BIND_ACCESSIBILITY_SERVICE",
            "android.permission.SYSTEM_ALERT_WINDOW",
            "android.permission.READ_SMS",
            "android.permission.RECEIVE_SMS",
            "android.permission.REQUEST_INSTALL_PACKAGES",
            "android.permission.CALL_PHONE"
    );

    /** 单 token 判定「高熵」的长度阈值。 */
    private static final int ENTROPY_TOKEN_MIN_LEN = 24;

    /** 执行启发式分析，返回信号列表（可能为空）。 */
    public List<Gen10Signal> check(Gen10Subject subject) {
        List<Gen10Signal> hits = new ArrayList<>();

        // 规则 1：高危权限组合（≥2 个高危权限 = 银行木马典型前提）
        int riskPerms = 0;
        for (String perm : subject.dangerousPermissions()) {
            if (perm != null && HIGH_RISK_PERMISSIONS.contains(perm)) {
                riskPerms++;
            }
        }
        if (riskPerms >= 3) {
            hits.add(new Gen10Signal(
                    "heuristic:perm-combo",
                    Gen10Verdict.MALICIOUS,
                    0.75f,
                    0.7f,
                    "高危权限三件套齐全（短信+无障碍+悬浮窗），银行木马典型前提",
                    "riskPerms=" + riskPerms));
        } else if (riskPerms == 2) {
            hits.add(new Gen10Signal(
                    "heuristic:perm-combo",
                    Gen10Verdict.SUSPICIOUS,
                    0.65f,
                    0.6f,
                    "命中 2 项高危权限组合，建议人工复核",
                    "riskPerms=" + riskPerms));
        }

        // 规则 2：无签名 APK（重打包/篡改特征）
        if (subject.isUnsignedApk()) {
            hits.add(new Gen10Signal(
                    "heuristic:unsigned-apk",
                    Gen10Verdict.SUSPICIOUS,
                    0.55f,
                    0.6f,
                    "APK 无有效签名，可能为篡改重打包",
                    "signer=empty"));
        }

        // 规则 3：DEX 数量异常（多 DEX 拼接绕过特征库）
        if (subject.dexHashCount() > 8) {
            hits.add(new Gen10Signal(
                    "heuristic:dex-explosion",
                    Gen10Verdict.SUSPICIOUS,
                    0.5f,
                    0.55f,
                    "DEX 文件数量异常（" + subject.dexHashCount() + " 个），疑似多 DEX 拼接绕过",
                    "dexCount=" + subject.dexHashCount()));
        }

        // 规则 4：仿冒热门应用（包名近似 + 签名不同 = 钓鱼）
        if (subject.popularPackageMimic()) {
            hits.add(new Gen10Signal(
                    "heuristic:mimic-popular",
                    Gen10Verdict.SUSPICIOUS,
                    0.7f,
                    0.65f,
                    "包名疑似仿冒热门应用且签名不一致，钓鱼高风险",
                    "pkg=" + subject.packageName()));
        }

        // 规则 5：超大匿名 APK
        if (subject.sizeBytes() > 200L * 1024 * 1024 && subject.packageName().isEmpty()) {
            hits.add(new Gen10Signal(
                    "heuristic:oversized-anon",
                    Gen10Verdict.SUSPICIOUS,
                    0.45f,
                    0.5f,
                    "200MB 以上无包名 APK，异常结构组合",
                    "size=" + subject.sizeBytes()));
        }

        // 规则 6：高熵嵌入 token（加壳/加密载荷特征）
        int highEntropyTokens = 0;
        for (String token : subject.embeddedTokens()) {
            if (token != null && token.length() >= ENTROPY_TOKEN_MIN_LEN && isHighEntropy(token)) {
                highEntropyTokens++;
            }
        }
        if (highEntropyTokens >= 3) {
            hits.add(new Gen10Signal(
                    "heuristic:token-entropy",
                    Gen10Verdict.SUSPICIOUS,
                    0.5f,
                    0.5f,
                    "检测到 " + highEntropyTokens + " 个高熵嵌入 token，疑似加壳/加密载荷",
                    "highEntropyTokens=" + highEntropyTokens));
        }

        return hits;
    }

    /** 简易香农熵判定：字符种类多样性 + 频率均衡度（避免真随机串误报不足）。 */
    static boolean isHighEntropy(String token) {
        int[] freq = new int[128];
        int distinct = 0;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c < 128) {
                if (freq[c] == 0) {
                    distinct++;
                }
                freq[c]++;
            }
        }
        double entropy = 0.0;
        int len = token.length();
        for (int f : freq) {
            if (f > 0) {
                double p = (double) f / len;
                entropy -= p * (Math.log(p) / Math.log(2));
            }
        }
        // 经验阈值：熵 > 4.0 bit/char 且字符种类 ≥ 12 视为高熵
        return entropy > 4.0 && distinct >= 12;
    }
}
