// 业务逻辑
package com.youlong.hd.shake;



















public final class ShakeDetector {

    
    public static final long GRID_NS = 20_000_000L;

    
    public static final long WINDOW_MS = 1500L;

    
    private static final float MAX_UPSCALE = 1.25f;

    
    private boolean hasRef;
    private long refTsNs;
    private float refX;
    private float refY;
    private float refZ;

    
    private long nextEvalNs;
    private float cellMaxDelta;

    
    private int hitCount;
    private long lastHitMs;

    
    private float lastMagnitude;

    
    public void reset() {
        hasRef = false;
        refTsNs = 0L;
        refX = refY = refZ = 0f;
        nextEvalNs = 0L;
        cellMaxDelta = 0f;
        hitCount = 0;
        lastHitMs = 0L;
        lastMagnitude = 0f;
    }

    
    public float getLastMagnitude() {
        return lastMagnitude;
    }

    









    public boolean update(long tsNs, float x, float y, float z,
                          float threshold, int hitsNeeded) {
        if (hitsNeeded <= 0 || threshold <= 0f) {
            reset();
            return false;
        }

        if (!hasRef) {
            
            
            hasRef = true;
            refTsNs = tsNs;
            refX = x;
            refY = y;
            refZ = z;
            nextEvalNs = tsNs + GRID_NS;
            cellMaxDelta = 0f;
            return false;
        }

        
        
        
        long sinceRef = tsNs - refTsNs;
        if (sinceRef < 0L || sinceRef > 500_000_000L) {
            refTsNs = tsNs;
            refX = x;
            refY = y;
            refZ = z;
            nextEvalNs = tsNs + GRID_NS;
            cellMaxDelta = 0f;
            return false;
        }

        float dx = x - refX;
        float dy = y - refY;
        float dz = z - refZ;
        float delta = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (delta > cellMaxDelta) {
            cellMaxDelta = delta;
        }

        if (tsNs < nextEvalNs) {
            return false;
        }

        
        float scale = (float) GRID_NS / (float) sinceRef;
        if (scale > MAX_UPSCALE) {
            scale = MAX_UPSCALE;
        }
        float magnitude = cellMaxDelta * scale;
        lastMagnitude = magnitude;

        long nowMs = tsNs / 1_000_000L;
        boolean fired = false;
        if (magnitude >= threshold) {
            if (hitCount == 0 || nowMs - lastHitMs > WINDOW_MS) {
                hitCount = 1;
            } else {
                hitCount++;
            }
            lastHitMs = nowMs;
            if (hitCount >= hitsNeeded) {
                hitCount = 0;
                fired = true;
            }
        } else if (hitCount > 0 && nowMs - lastHitMs > WINDOW_MS) {
            
            hitCount = 0;
        }

        
        refTsNs = tsNs;
        refX = x;
        refY = y;
        refZ = z;
        cellMaxDelta = 0f;

        
        nextEvalNs += GRID_NS;
        if (tsNs - nextEvalNs > GRID_NS * 2L) {
            nextEvalNs = tsNs + GRID_NS;
        }
        return fired;
    }
}
