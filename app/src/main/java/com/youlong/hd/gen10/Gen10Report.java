package com.youlong.hd.gen10;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Gen-10 判定报告（十代输出契约）。
 *
 * <p>相比老版「certain/suspect 两档列表」，Gen-10 输出带置信度的连续裁决：
 * <ul>
 *   <li>{@code fusedScore}：六引擎加权融合风险分（0-100）。</li>
 *   <li>{@code confidence}：裁决置信度（0-100）—— 由证据强度与引擎一致性共同决定。</li>
 *   <li>{@code engineScores}：每引擎风险分（可审计）。</li>
 *   <li>{@code signals}：完整理由链。</li>
 * </ul>
 *
 * <p>不可变；signals/engineScores 防御性只读视图。
 */
public final class Gen10Report {

    private final Gen10Verdict verdict;
    private final int confidence;
    private final int fusedScore;
    private final List<Gen10Signal> signals;
    private final Map<String, Integer> engineScores;
    private final String signaturePackVersion;
    private final long durationMs;
    private final String family;

    public Gen10Report(
            Gen10Verdict verdict,
            int confidence,
            int fusedScore,
            List<Gen10Signal> signals,
            Map<String, Integer> engineScores,
            String signaturePackVersion,
            long durationMs,
            String family) {
        if (verdict == null) {
            throw new IllegalArgumentException("verdict 不能为空");
        }
        if (confidence < 0 || confidence > 100) {
            throw new IllegalArgumentException("confidence 必须在 [0,100]：" + confidence);
        }
        if (fusedScore < 0 || fusedScore > 100) {
            throw new IllegalArgumentException("fusedScore 必须在 [0,100]：" + fusedScore);
        }
        this.verdict = verdict;
        this.confidence = confidence;
        this.fusedScore = fusedScore;
        this.signals = Collections.unmodifiableList(signals);
        this.engineScores = Collections.unmodifiableMap(new LinkedHashMap<>(engineScores));
        this.signaturePackVersion = signaturePackVersion == null ? "" : signaturePackVersion;
        this.durationMs = durationMs;
        this.family = family == null ? "" : family;
    }

    public Gen10Verdict verdict() {
        return verdict;
    }

    public int confidence() {
        return confidence;
    }

    public int fusedScore() {
        return fusedScore;
    }

    public List<Gen10Signal> signals() {
        return signals;
    }

    public Map<String, Integer> engineScores() {
        return engineScores;
    }

    public String signaturePackVersion() {
        return signaturePackVersion;
    }

    public long durationMs() {
        return durationMs;
    }

    /** 恶意家族（如 banking-trojan），无家族为空串。 */
    public String family() {
        return family;
    }

    @Override
    public String toString() {
        return "Gen10Report{" + verdict + ",conf=" + confidence + ",score=" + fusedScore
                + ",engines=" + engineScores + "}";
    }
}
