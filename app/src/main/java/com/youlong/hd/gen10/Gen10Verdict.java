package com.youlong.hd.gen10;

/**
 * Gen-10 判定等级（十代引擎核心契约）。
 *
 * <p>与老版 VirusDb 的「命中/未命中」二元结论不同，Gen-10 引入四级裁决：
 * <ul>
 *   <li>{@link #CLEAN}：所有引擎均给出正向安全证据（白名单命中或全引擎零风险信号）。</li>
 *   <li>{@link #UNKNOWN}：无有效信号（引擎异常/证据不足）——<b>绝不静默放行</b>。</li>
 *   <li>{@link #SUSPICIOUS}：存在可疑信号但未达恶意阈值。</li>
 *   <li>{@link #MALICIOUS}：恶意证据确凿（哈希黑名单/高危组合/云查杀确认）。</li>
 * </ul>
 *
 * <p>严重度比较必须使用 {@link #severityWeight()}，禁止用 ordinal —— 与主仓
 * Abyss-Tools N-VIR-002 的 B-FIX 教训一致：枚举声明序会被成员 compareTo
 * 遮蔽扩展运算符，历史上曾把 UNKNOWN 排到 MALICIOUS 之上导致云不可达
 * 覆盖本地恶意结论。
 */
public enum Gen10Verdict {
    /** 安全：severityWeight 最低。 */
    CLEAN(0),
    /** 未知：fail-closed 语义下不允许当 CLEAN 处理。 */
    UNKNOWN(1),
    /** 可疑。 */
    SUSPICIOUS(2),
    /** 恶意。 */
    MALICIOUS(3);

    private final int severityWeight;

    Gen10Verdict(int severityWeight) {
        this.severityWeight = severityWeight;
    }

    /** 严重度权重（升序）：聚合比较唯一合法入口。 */
    public int severityWeight() {
        return severityWeight;
    }

    /** 取两者中更严重的等级（按 severityWeight 比较）。 */
    public Gen10Verdict worseOf(Gen10Verdict other) {
        return other.severityWeight > this.severityWeight ? other : this;
    }
}
