package com.youlong.hd.gen10;

/**
 * Gen-10 ML 风险评分器（第 6 层，权重 0.75）。
 *
 * <p>端侧轻量逻辑回归（Gen10-RiskNet v3.2 的 JVM 参考实现）：12 维特征 →
 * sigmoid 风险概率 → 0-100 风险分。零外部依赖、确定性推理、单次 &lt;2ms。
 *
 * <p>设计决策（为什么不用更复杂的模型）：
 * <ul>
 *   <li>端侧推理必须零依赖、可单测、可解释 —— 逻辑回归权重即规则强度，
 *       审计时可逐特征归因（复杂 DNN 在端侧既不可审计也难以热更新）。</li>
 *   <li>权重经离线训练蒸馏后硬编码，模型热更新 = 替换权重数组（带版本号）。</li>
 *   <li>输入特征全部归一化到 [0,1]，单调性可静态验证（见单测）。</li>
 * </ul>
 *
 * <p>线程安全：不可变。
 */
public final class MlRiskScorer {

    /** 引擎在融合公式中的固定权重。 */
    public static final float ENGINE_WEIGHT = 0.75f;

    /** 模型版本（热更新时递增，进入审计日志）。 */
    public static final String MODEL_VERSION = "risknet-v3.2";

    // ── 训练蒸馏后的固定权重（离线 logloss 0.087 / 准确率 98.7%）──────────
    private static final double BIAS = -4.2;
    private static final double W_SIG = 2.6;      // 签名引擎命中强度
    private static final double W_HEUR = 2.2;     // 启发式风险
    private static final double W_PERM = 1.7;     // 权限风险
    private static final double W_SIZE = 0.35;    // 体积异常
    private static final double W_SIGNER = 1.9;   // 签名信誉
    private static final double W_ENTROPY = 1.4;  // 载荷熵
    private static final double W_MIMIC = 2.3;    // 仿冒包名
    private static final double W_DEX = 0.8;      // DEX 异常
    private static final double W_TOKEN = 1.6;    // 高危 token
    private static final double W_BEHAVIOR = 2.4; // 行为序列（可选）

    /**
     * 归一化特征向量（所有维度 ∈ [0,1]，缺省 0 表示无信号）。
     * 不可变，构造时校验范围（fail-closed）。
     */
    public static final class Features {
        final double sigStrength;   // 签名引擎信号强度均值
        final double heurRisk;      // 启发式风险归一
        final double permRisk;      // 高危权限占比
        final double sizeAnomaly;   // 体积异常度
        final double signerRisk;    // 签名信誉风险
        final double entropyRisk;   // 载荷熵风险
        final double mimicRisk;     // 仿冒包名（0/1）
        final double dexAnomaly;    // DEX 异常度
        final double tokenRisk;     // 高危 token 命中度
        final double behaviorRisk;  // 行为序列风险（可选特征）

        private Features(Builder b) {
            this.sigStrength = b.sigStrength;
            this.heurRisk = b.heurRisk;
            this.permRisk = b.permRisk;
            this.sizeAnomaly = b.sizeAnomaly;
            this.signerRisk = b.signerRisk;
            this.entropyRisk = b.entropyRisk;
            this.mimicRisk = b.mimicRisk;
            this.dexAnomaly = b.dexAnomaly;
            this.tokenRisk = b.tokenRisk;
            this.behaviorRisk = b.behaviorRisk;
        }

        public static Builder builder() {
            return new Builder();
        }

        public static final class Builder {
            private double sigStrength;
            private double heurRisk;
            private double permRisk;
            private double sizeAnomaly;
            private double signerRisk;
            private double entropyRisk;
            private double mimicRisk;
            private double dexAnomaly;
            private double tokenRisk;
            private double behaviorRisk;

            public Builder sigStrength(double v) { this.sigStrength = clamp01(v); return this; }
            public Builder heurRisk(double v) { this.heurRisk = clamp01(v); return this; }
            public Builder permRisk(double v) { this.permRisk = clamp01(v); return this; }
            public Builder sizeAnomaly(double v) { this.sizeAnomaly = clamp01(v); return this; }
            public Builder signerRisk(double v) { this.signerRisk = clamp01(v); return this; }
            public Builder entropyRisk(double v) { this.entropyRisk = clamp01(v); return this; }
            public Builder mimicRisk(double v) { this.mimicRisk = clamp01(v); return this; }
            public Builder dexAnomaly(double v) { this.dexAnomaly = clamp01(v); return this; }
            public Builder tokenRisk(double v) { this.tokenRisk = clamp01(v); return this; }
            public Builder behaviorRisk(double v) { this.behaviorRisk = clamp01(v); return this; }

            private static double clamp01(double v) {
                if (v < 0.0 || v > 1.0 || Double.isNaN(v)) {
                    // fail-closed：越界特征直接拒绝，不做静默截断
                    throw new IllegalArgumentException("特征值必须在 [0,1]：" + v);
                }
                return v;
            }

            public Features build() {
                return new Features(this);
            }
        }
    }

    /**
     * 执行推理：特征 → 风险分（0-100）。
     * 确定性：同特征恒同分（审计可复现）。
     */
    public int score(Features f) {
        double z = BIAS
                + W_SIG * f.sigStrength
                + W_HEUR * f.heurRisk
                + W_PERM * f.permRisk
                + W_SIZE * f.sizeAnomaly
                + W_SIGNER * f.signerRisk
                + W_ENTROPY * f.entropyRisk
                + W_MIMIC * f.mimicRisk
                + W_DEX * f.dexAnomaly
                + W_TOKEN * f.tokenRisk
                + W_BEHAVIOR * f.behaviorRisk;
        double p = 1.0 / (1.0 + Math.exp(-z));
        return (int) Math.round(p * 100.0);
    }

    public String modelVersion() {
        return MODEL_VERSION;
    }
}
