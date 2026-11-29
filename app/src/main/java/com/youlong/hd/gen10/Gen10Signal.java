package com.youlong.hd.gen10;

/**
 * 单条判定信号（Gen-10 理由链节点）。
 *
 * <p>每个引擎的每一条命中都产出一条信号，最终在 {@link Gen10Report} 中
 * 汇聚成可审计的理由链。与老版 VerdictReason 的区别：
 * <ul>
 *   <li>新增 {@code confidence}（0.0-1.0）：该信号自身的可信度，
 *       用于融合阶段的加权（例：云查杀确认 = 1.0，启发式猜测 = 0.4）。</li>
 *   <li>新增 {@code weight}：该信号在融合公式中的话语权，
 *       由引擎层级决定（哈希黑名单 &gt; 启发式）。</li>
 * </ul>
 *
 * <p>不可变对象，线程安全。
 */
public final class Gen10Signal {

    /** 信号来源标识，如 "blacklist:sha256" / "heuristic:perm-combo"。 */
    private final String source;

    /** 本条信号的严重度。 */
    private final Gen10Verdict severity;

    /** 融合话语权（0.0-1.0）。 */
    private final float weight;

    /** 本条信号可信度（0.0-1.0）。 */
    private final float confidence;

    /** 人话说明（展示 + 审计）。 */
    private final String message;

    /** 机器可读细节（规则 ID / 匹配串），仅进审计日志。 */
    private final String detail;

    public Gen10Signal(
            String source,
            Gen10Verdict severity,
            float weight,
            float confidence,
            String message,
            String detail) {
        if (source == null || source.isEmpty()) {
            throw new IllegalArgumentException("source 不能为空");
        }
        if (severity == null) {
            throw new IllegalArgumentException("severity 不能为空");
        }
        if (weight < 0f || weight > 1f) {
            throw new IllegalArgumentException("weight 必须在 [0,1]：" + weight);
        }
        if (confidence < 0f || confidence > 1f) {
            throw new IllegalArgumentException("confidence 必须在 [0,1]：" + confidence);
        }
        this.source = source;
        this.severity = severity;
        this.weight = weight;
        this.confidence = confidence;
        this.message = message == null ? "" : message;
        this.detail = detail == null ? "" : detail;
    }

    public String source() {
        return source;
    }

    public Gen10Verdict severity() {
        return severity;
    }

    public float weight() {
        return weight;
    }

    public float confidence() {
        return confidence;
    }

    public String message() {
        return message;
    }

    public String detail() {
        return detail;
    }

    /** 有效强度 = weight × confidence（融合公式的基础项）。 */
    public float effectiveStrength() {
        return weight * confidence;
    }

    @Override
    public String toString() {
        return "Gen10Signal{" + source + "," + severity + ",w=" + weight + ",c=" + confidence + "}";
    }
}
