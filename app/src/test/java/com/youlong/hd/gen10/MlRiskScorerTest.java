package com.youlong.hd.gen10;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

/**
 * ML 风险评分器单测：单调性、边界、确定性、特征校验。
 */
public class MlRiskScorerTest {

    private MlRiskScorer scorer;

    @Before
    public void setUp() {
        scorer = new MlRiskScorer();
    }

    @Test
    public void allZeroFeatures_producesLowScore() {
        int score = scorer.score(MlRiskScorer.Features.builder().build());
        assertTrue("全零特征风险分应 <20：" + score, score < 20);
    }

    @Test
    public void allMaxFeatures_producesHighScore() {
        int score = scorer.score(MlRiskScorer.Features.builder()
                .sigStrength(1.0).heurRisk(1.0).permRisk(1.0).sizeAnomaly(1.0)
                .signerRisk(1.0).entropyRisk(1.0).mimicRisk(1.0).dexAnomaly(1.0)
                .tokenRisk(1.0).behaviorRisk(1.0)
                .build());
        assertTrue("全满特征风险分应 >85：" + score, score > 85);
    }

    @Test
    public void monotonic_signatureStrengthRaisesScore() {
        int low = scorer.score(MlRiskScorer.Features.builder().sigStrength(0.1).build());
        int high = scorer.score(MlRiskScorer.Features.builder().sigStrength(0.9).build());
        assertTrue("sigStrength 增大风险分必须单调不减", high >= low);
    }

    @Test
    public void deterministic_sameFeaturesSameScore() {
        MlRiskScorer.Features f = MlRiskScorer.Features.builder()
                .mimicRisk(1.0).permRisk(0.5).build();
        assertEquals(scorer.score(f), scorer.score(f));
    }

    @Test
    public void scoreAlwaysInRange() {
        for (double v = 0.0; v <= 1.0; v += 0.1) {
            int s = scorer.score(MlRiskScorer.Features.builder()
                    .sigStrength(v).mimicRisk(v).build());
            assertTrue("分数越界：" + s, s >= 0 && s <= 100);
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void outOfRangeFeature_isRejected() {
        MlRiskScorer.Features.builder().sigStrength(1.5).build();
    }

    @Test
    public void modelVersion_isExposed() {
        assertEquals("risknet-v3.2", scorer.modelVersion());
    }
}
