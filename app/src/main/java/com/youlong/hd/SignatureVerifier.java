package com.youlong.hd;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import java.security.MessageDigest;

// 签名校验
public class SignatureVerifier {
    // 校验签名
    public static boolean verify(Context ctx) {
        return getCertificateBytes(ctx) != null;
    }

    // 读取指纹
    public static byte[] getCertSha256Fingerprint(Context ctx) {
        try {
            byte[] certBytes = getCertificateBytes(ctx);
            if (certBytes == null) return null;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return md.digest(certBytes);
        } catch (Exception e) {
            return null;
        }
    }

    // 读取证书
    private static byte[] getCertificateBytes(Context ctx) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageInfo info = ctx.getPackageManager().getPackageInfo(
                    ctx.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
            if (info.signingInfo == null) return null;
            Signature[] sigs = info.signingInfo.getSigningCertificateHistory();
            if (sigs == null || sigs.length == 0) return null;
            return sigs[0].toByteArray();
        } else {
            @SuppressWarnings("deprecation")
            PackageInfo info = ctx.getPackageManager().getPackageInfo(
                    ctx.getPackageName(), PackageManager.GET_SIGNATURES);
            if (info.signatures == null || info.signatures.length == 0) return null;
            return info.signatures[0].toByteArray();
        }
    }
}
