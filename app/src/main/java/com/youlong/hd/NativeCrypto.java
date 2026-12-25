// 业务逻辑
package com.youlong.hd;












public final class NativeCrypto {

    private static volatile boolean sLoaded = false;

    static {
        try {
            System.loadLibrary("nativecrypto");
            sLoaded = true;
        } catch (Throwable e) {
            
            
            sLoaded = false;
        }
    }

    private NativeCrypto() {}

    
    public static boolean isNativeLoaded() {
        return sLoaded;
    }

    
    public static native byte[] deriveSeedForFallback();

    
    public static native byte[] deriveSaltForFallback();

    




    public static native byte[] deriveKey(byte[] fingerprint);

    






    public static native byte[] decrypt(byte[] iv, byte[] ciphertext, byte[] fingerprint);

    








    public static native boolean isTracerAttached();

    
    public static native boolean detectFrida();

    
    static {
        
    }
}
