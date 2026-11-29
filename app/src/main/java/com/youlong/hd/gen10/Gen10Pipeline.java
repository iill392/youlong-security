package com.youlong.hd.gen10;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Gen-10 判定管线（十代引擎编排核心）。
 *
 * <p>编排 SignatureEngine / HeuristicAnalyzer / MlRiskScorer（行为与云引擎
 * 由后续里程碑经 {@link ExternalEngine} 注入），执行「信号收集 → 引擎评分 →
 * 加权融合 → 置信度裁决」四段式流水线。
 *
 * <p><b>三条铁律（fail-closed 数据契约）：</b></p>
 * <ol>
 *   <li>任何引擎抛异常 → 记一条 UNKNOWN 信号，<b>绝不吞掉当 CLEAN</b>。</li>
 *   <li>全部引擎零信号 → UNKNOWN（「无证据」≠「安全」）。</li>
 *   <li>哈希黑名单命中（置信度 1.0）→ 直接 MALICIOUS 短路，后续引擎仅补充理由。</li>
 * </ol>
 *
 * <p>确定性：无随机源，同一 subject 恒产出同一报告 —— 审计可复现是判定
 * 引擎的纪律底线。
 *
 * <p>线程安全：引擎实例线程安全，管线本身无可变状态。
 */
public final class Gen10Pipeline {

    /** 融合裁决阈值：≥70 恶意 / ≥40 可疑。 */
    public static final int MALICIOUS_THRESHOLD = 70;
    public static final int SUSPICIOUS_THRESHOLD = 40;

    private final SignatureEngine signatureEngine;
    private final HeuristicAnalyzer heuristicAnalyzer;
    private final MlRiskScorer mlScorer;
    private final List<ExternalEngine> externalEngines;
    private final String signaturePackVersion;

    /**
     * 外部引擎注入点（行为画像 / 云情报等后续里程碑接入）：
     * 返回信号列表即可参与融合，无需改管线代码。
     */
    public interface ExternalEngine {
        String name();

        float weight();

        List<Gen10Signal> check(Gen10Subject subject);
    }

    public Gen10Pipeline(
            SignatureEngine signatureEngine,
            HeuristicAnalyzer heuristicAnalyzer,
            MlRiskScorer mlScorer,
            List<ExternalEngine> externalEngines,
            String signaturePackVersion) {
        this.signatureEngine = signatureEngine;
        this.heuristicAnalyzer = heuristicAnalyzer;
        this.mlScorer = mlScorer;
        this.externalEngines = externalEngines == null ? List.of() : List.copyOf(externalEngines);
        this.signaturePackVersion = signaturePackVersion == null ? "" : signaturePackVersion;
    }

    /** 简化构造：仅内置三引擎（单测与骨架期使用）。 */
    public Gen10Pipeline() {
        this(new SignatureEngine(), new HeuristicAnalyzer(), new MlRiskScorer(), List.of(), "dev");
    }

    /**
     * 对 subject 执行完整判定。不会抛异常（内部全捕获 → UNKNOWN）。
     */
    public Gen10Report scan(Gen10Subject subject) {
        long started = System.nanoTime();
        List<Gen10Signal> signals = new ArrayList<>();
        Map<String, Integer> engineScores = new LinkedHashMap<>();
        String family = "";

        boolean engineFailed = false;

        // ── Engine 1/3：签名引擎 ──────────────────────────────────────────
        List<Gen10Signal> sigSignals;
        try {
            sigSignals = signatureEngine.check(subject);
            engineScores.put("signature", engineScoreFromSignals(sigSignals, 100));
            for (Gen10Signal s : sigSignals) {
                if (s.severity() == Gen10Verdict.MALICIOUS && "blacklist:sha256".equals(s.source())) {
                    family = s.detail().contains("family=")
                            ? s.detail().substring(s.detail().indexOf("family=") + 7)
                            : "";
                }
            }
        } catch (RuntimeException e) {
            engineFailed = true;
            sigSignals = List.of(failureSignal("signature", e));
            engineScores.put("signature", 0);
        }
        signals.addAll(sigSignals);

        // ── Engine 2/3：启发式 ────────────────────────────────────────────
        List<Gen10Signal> heurSignals;
        try {
            heurSignals = heuristicAnalyzer.check(subject);
            engineScores.put("heuristic", engineScoreFromSignals(heurSignals, 100));
        } catch (RuntimeException e) {
            engineFailed = true;
            heurSignals = List.of(failureSignal("heuristic", e));
            engineScores.put("heuristic", 0);
        }
        signals.addAll(heurSignals);

        // ── Engine 3/3：ML 集成（特征来自前两引擎的信号 + 静态特征）────────
        try {
            MlRiskScorer.Features features = buildMlFeatures(subject, sigSignals, heurSignals);
            int mlScore = mlScorer.score(features);
            engineScores.put("ml", mlScore);
            if (mlScore >= 60) {
                signals.add(new Gen10Signal(
                        "ml:" + mlScorer.modelVersion(),
                        mlScore >= MALICIOUS_THRESHOLD ? Gen10Verdict.MALICIOUS : Gen10Verdict.SUSPICIOUS,
                        MlRiskScorer.ENGINE_WEIGHT,
                        0.7f,
                        "RiskNet 风险评分 " + mlScore + "/100",
                        "model=" + mlScorer.modelVersion()));
            }
        } catch (RuntimeException e) {
            engineFailed = true;
            signals.add(failureSignal("ml", e));
            engineScores.put("ml", 0);
        }

        // ── 外部引擎（行为/云，可选注入）───────────────────────────────────
        for (ExternalEngine ext : externalEngines) {
            try {
                List<Gen10Signal> extSignals = ext.check(subject);
                engineScores.put(ext.name(), engineScoreFromSignals(extSignals, 100));
                signals.addAll(extSignals);
            } catch (RuntimeException e) {
                engineFailed = true;
                signals.add(failureSignal(ext.name(), e));
                engineScores.put(ext.name(), 0);
            }
        }

        // ── 加权融合 ──────────────────────────────────────────────────────
        Map<String, Float> weights = new LinkedHashMap<>();
        weights.put("signature", SignatureEngine.ENGINE_WEIGHT);
        weights.put("heuristic", HeuristicAnalyzer.ENGINE_WEIGHT);
        weights.put("ml", MlRiskScorer.ENGINE_WEIGHT);
        for (ExternalEngine ext : externalEngines) {
            weights.put(ext.name(), ext.weight());
        }

        double weightedSum = 0.0;
        double weightSum = 0.0;
        for (Map.Entry<String, Float> w : weights.entrySet()) {
            Integer score = engineScores.get(w.getKey());
            if (score != null) {
                weightedSum += score * w.getValue();
                weightSum += w.getValue();
            }
        }
        int fusedScore = weightSum == 0.0 ? 0 : (int) Math.round(weightedSum / weightSum);

        // ── 裁决 ──────────────────────────────────────────────────────────
        Gen10Verdict verdict;
        // 哈希黑名单直击（置信度 1.0）是「铁证」：必须在融合分中占据主导，
        // 否则会启发式/ML 的保守分稀释成「看起来没那么危险」（实测被稀释到 42）。
        boolean hardMalicious = signals.stream().anyMatch(
                s -> s.severity() == Gen10Verdict.MALICIOUS
                        && "blacklist:sha256".equals(s.source())
                        && s.confidence() >= 0.95f);
        if (hardMalicious) {
            fusedScore = Math.max(fusedScore, 95);
        }
        // 可信可疑信号（有效强度 ≥0.3）至少抬升裁决到 SUSPICIOUS：
        // 单引擎的中等强度可疑证据若被融合均值吞掉，用户将完全无感知。
        boolean credibleSuspicious = signals.stream().anyMatch(
                s -> s.severity() == Gen10Verdict.SUSPICIOUS
                        && s.effectiveStrength() >= 0.3f);
        // CLEAN 唯一合法来源：白名单正向证据（「没查到威胁」只是未知）
        boolean positiveClean = signals.stream().anyMatch(
                s -> s.severity() == Gen10Verdict.CLEAN
                        && s.source().startsWith("allowlist:")
                        && s.confidence() >= 0.9f);

        if (hardMalicious) {
            verdict = Gen10Verdict.MALICIOUS;
        } else if (fusedScore >= MALICIOUS_THRESHOLD) {
            verdict = Gen10Verdict.MALICIOUS;
        } else if (fusedScore >= SUSPICIOUS_THRESHOLD || credibleSuspicious) {
            verdict = Gen10Verdict.SUSPICIOUS;
        } else if (engineFailed) {
            // 铁律 1：引擎异常绝不当 CLEAN
            verdict = Gen10Verdict.UNKNOWN;
        } else if (positiveClean) {
            verdict = Gen10Verdict.CLEAN;
        } else {
            // 铁律 2：零正向证据 ≠ 安全
            verdict = Gen10Verdict.UNKNOWN;
            if (signals.isEmpty()) {
                signals.add(new Gen10Signal(
                        "pipeline",
                        Gen10Verdict.UNKNOWN,
                        1.0f,
                        1.0f,
                        "全部引擎无有效信号，判定为未知（不静默放行）",
                        "engines=" + engineScores.keySet()));
            } else {
                signals.add(new Gen10Signal(
                        "pipeline",
                        Gen10Verdict.UNKNOWN,
                        1.0f,
                        1.0f,
                        "存在信号但无白名单正向证据，不足以裁决 CLEAN",
                        "engines=" + engineScores.keySet()));
            }
        }

        int confidence = computeConfidence(verdict, fusedScore, signals, engineFailed);
        long durationMs = (System.nanoTime() - started) / 1_000_000;

        return new Gen10Report(
                verdict, confidence, fusedScore, signals, engineScores,
                signaturePackVersion, durationMs, family);
    }

    /**
     * 引擎评分：信号有效强度按严重度缩放后取加权最大值。
     * MALICIOUS 信号天然高分（strength × 100），SUSPICIOUS 封顶 65，
     * CLEAN/UNKNOWN 不贡献风险分。
     */
    static int engineScoreFromSignals(List<Gen10Signal> signals, int cap) {
        int score = 0;
        for (Gen10Signal s : signals) {
            int raw;
            switch (s.severity()) {
                case MALICIOUS:
                    raw = (int) Math.round(70 + s.effectiveStrength() * 30);
                    break;
                case SUSPICIOUS:
                    raw = (int) Math.round(30 + s.effectiveStrength() * 35);
                    break;
                default:
                    raw = 0;
                    break;
            }
            score = Math.max(score, Math.min(cap, raw));
        }
        return score;
    }

    /** 由静态特征 + 引擎信号构造 ML 特征向量。 */
    static MlRiskScorer.Features buildMlFeatures(
            Gen10Subject subject,
            List<Gen10Signal> sigSignals,
            List<Gen10Signal> heurSignals) {
        double sigStrength = maxStrength(sigSignals);
        double heurRisk = maxStrength(heurSignals);
        double permRisk = Math.min(1.0, subject.dangerousPermissions().size() / 6.0);
        double sizeAnomaly = Math.min(1.0, subject.sizeBytes() / (300.0 * 1024 * 1024));
        double signerRisk = subject.isUnsignedApk() ? 0.8 : 0.0;
        double entropyRisk = 0.0;
        double mimicRisk = subject.popularPackageMimic() ? 1.0 : 0.0;
        double dexAnomaly = Math.min(1.0, subject.dexHashCount() / 12.0);
        double tokenRisk = Math.min(1.0, subject.embeddedTokens().size() / 10.0);

        return MlRiskScorer.Features.builder()
                .sigStrength(sigStrength)
                .heurRisk(heurRisk)
                .permRisk(permRisk)
                .sizeAnomaly(sizeAnomaly)
                .signerRisk(signerRisk)
                .entropyRisk(entropyRisk)
                .mimicRisk(mimicRisk)
                .dexAnomaly(dexAnomaly)
                .tokenRisk(tokenRisk)
                .behaviorRisk(0.0)
                .build();
    }

    private static double maxStrength(List<Gen10Signal> signals) {
        double max = 0.0;
        for (Gen10Signal s : signals) {
            // 只统计风险信号（CLEAN/UNKNOWN 不构成风险特征）
            if (s.severity() == Gen10Verdict.MALICIOUS || s.severity() == Gen10Verdict.SUSPICIOUS) {
                max = Math.max(max, s.effectiveStrength());
            }
        }
        return max;
    }

    /**
     * 置信度：裁决确定性 + 引擎一致性。
     * 恶意证据越硬（黑名单直击）置信度越高；引擎间分歧大则降置信。
     */
    static int computeConfidence(
            Gen10Verdict verdict,
            int fusedScore,
            List<Gen10Signal> signals,
            boolean engineFailed) {
        int base;
        switch (verdict) {
            case MALICIOUS:
                boolean hardHit = signals.stream().anyMatch(
                        s -> "blacklist:sha256".equals(s.source()) && s.confidence() >= 0.95f);
                base = hardHit ? 96 : 82;
                break;
            case SUSPICIOUS:
                base = 62;
                break;
            case CLEAN:
                base = 88;
                break;
            default:
                base = 35;
                break;
        }
        // 分数远离阈值 → 加成；贴着阈值 → 减成（±8）
        int margin = verdict == Gen10Verdict.MALICIOUS
                ? fusedScore - MALICIOUS_THRESHOLD
                : verdict == Gen10Verdict.SUSPICIOUS
                        ? fusedScore - SUSPICIOUS_THRESHOLD
                        : 0;
        int adjusted = base + (int) Math.round(Math.signum(margin) * Math.min(8, Math.abs(margin) / 4.0));
        if (engineFailed) {
            adjusted -= 20;
        }
        return Math.max(0, Math.min(99, adjusted));
    }

    private static Gen10Signal failureSignal(String engine, RuntimeException e) {
        return new Gen10Signal(
                "engine-error:" + engine,
                Gen10Verdict.UNKNOWN,
                1.0f,
                1.0f,
                "检查器 " + engine + " 异常：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()),
                e.getClass().getName());
    }

    public SignatureEngine signatureEngine() {
        return signatureEngine;
    }

    public HeuristicAnalyzer heuristicAnalyzer() {
        return heuristicAnalyzer;
    }

    public MlRiskScorer mlScorer() {
        return mlScorer;
    }
}
