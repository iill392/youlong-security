// 回归测试
package com.youlong.hd.shake;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;









public class ShakeDetectorTest {

    private static final float GRAVITY = 9.81f;
    
    private static final long T0 = 1_000_000_000L;

    






    private static long triggerTimeMs(float threshold, int hitsNeeded,
                                      double hz, double amp, double freq, double seconds) {
        ShakeDetector detector = new ShakeDetector();
        int samples = (int) Math.round(hz * seconds);
        for (int i = 0; i < samples; i++) {
            double t = i / hz;
            float x = (float) (amp * Math.sin(2 * Math.PI * freq * t));
            float y = (float) (amp * 0.35 * Math.cos(2 * Math.PI * freq * t));
            long ts = T0 + (long) (t * 1e9);
            if (detector.update(ts, x, y, GRAVITY, threshold, hitsNeeded)) {
                return (long) (t * 1000);
            }
        }
        return -1L;
    }

    
    private static boolean legacyTriggers(double hz, double amp, double freq, double seconds,
                                          float threshold, int hitsNeeded) {
        float lastX = 0f, lastY = 0f, lastZ = 0f;
        boolean hasLast = false;
        int count = 0;
        long lastHitMs = 0L;
        int samples = (int) Math.round(hz * seconds);
        for (int i = 0; i < samples; i++) {
            double t = i / hz;
            float x = (float) (amp * Math.sin(2 * Math.PI * freq * t));
            float y = (float) (amp * 0.35 * Math.cos(2 * Math.PI * freq * t));
            float z = GRAVITY;
            if (!hasLast) {
                lastX = x;
                lastY = y;
                lastZ = z;
                hasLast = true;
                continue;
            }
            float dx = x - lastX;
            float dy = y - lastY;
            float dz = z - lastZ;
            lastX = x;
            lastY = y;
            lastZ = z;
            float mag = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (mag < threshold) {
                continue;
            }
            long nowMs = (long) (t * 1000);
            if (count == 0 || nowMs - lastHitMs > ShakeDetector.WINDOW_MS) {
                count = 1;
            } else {
                count++;
            }
            lastHitMs = nowMs;
            if (count >= hitsNeeded) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void sameShakeTriggersAtEverySampleRate() {
        
        double amp = 20.0;
        double freq = 6.0;
        for (double hz : new double[] { 50, 100, 200, 500 }) {
            long t = triggerTimeMs(13.5f, 4, hz, amp, freq, 3.0);
            assertTrue("采样率 " + hz + "Hz 下同一份力度应当能触发", t >= 0);
        }
        
        assertTrue("12.5Hz 慢采样也应触发",
                triggerTimeMs(13.5f, 4, 12.5, 35.0, 4.0, 3.0) >= 0);
    }

    @Test
    public void legacyDeltaMetricIsSampleRateDependent() {
        double amp = 20.0;
        double freq = 6.0;
        float threshold = 13.5f;
        int hits = 4;

        assertTrue("50Hz 机上旧算法能触发（所以开发者自测正常）",
                legacyTriggers(50, amp, freq, 3.0, threshold, hits));
        assertFalse("200Hz 机上旧算法永远达不到阈值（用户摇不出来）",
                legacyTriggers(200, amp, freq, 3.0, threshold, hits));

        
        assertTrue(triggerTimeMs(threshold, hits, 50, amp, freq, 3.0) >= 0);
        assertTrue(triggerTimeMs(threshold, hits, 200, amp, freq, 3.0) >= 0);
    }

    @Test
    public void hardLevelIsReachableButStricterThanNormal() {
        
        
        
        assertTrue("用力档：20 m/s² 应当触发",
                triggerTimeMs(13.5f, 4, 50, 20.0, 6.0, 3.0) >= 0);
        assertFalse("猛摇档：同一力度不应触发",
                triggerTimeMs(18f, 5, 50, 20.0, 6.0, 3.0) >= 0);
        assertTrue("猛摇档：26 m/s² 应当触发",
                triggerTimeMs(18f, 5, 50, 26.0, 6.0, 3.0) >= 0);
    }

    @Test
    public void walkingDoesNotTrigger() {
        
        for (double hz : new double[] { 50, 100, 200 }) {
            assertTrue("走路不应触发（" + hz + "Hz）",
                    triggerTimeMs(10f, 3, hz, 5.0, 2.0, 8.0) < 0);
        }
    }

    @Test
    public void singlePeakIsNotEnough() {
        ShakeDetector detector = new ShakeDetector();
        long ts = T0;
        
        assertFalse(detector.update(ts, 80f, 0f, GRAVITY, 13.5f, 4));
        for (int i = 1; i < 30; i++) {
            ts = T0 + i * ShakeDetector.GRID_NS;
            assertFalse(detector.update(ts, 0f, 0f, GRAVITY, 13.5f, 4));
        }
    }

    @Test
    public void firstSampleAfterResetIsNotAPeak() {
        ShakeDetector detector = new ShakeDetector();
        
        assertFalse(detector.update(T0, 30f, 0f, GRAVITY, 10f, 3));
        for (int i = 1; i < 40; i++) {
            long ts = T0 + (long) i * ShakeDetector.GRID_NS;
            assertFalse(detector.update(ts, 30f, 0f, GRAVITY, 10f, 3));
        }
    }

    @Test
    public void longGapDoesNotProduceStalePeak() {
        ShakeDetector detector = new ShakeDetector();
        for (int i = 0; i < 10; i++) {
            detector.update(T0 + (long) i * ShakeDetector.GRID_NS, 0f, 0f, GRAVITY, 10f, 3);
        }
        
        long resume = T0 + 2_000_000_000L;
        assertFalse(detector.update(resume, 0f, 0f, GRAVITY, 10f, 3));
        assertFalse(detector.update(resume + ShakeDetector.GRID_NS, 0f, 0f, GRAVITY, 10f, 3));
    }
}
