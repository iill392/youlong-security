package com.youlong.hd.gen10;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.List;

/**
 * 启发式分析器单测：规则命中与不误报。
 */
public class HeuristicAnalyzerTest {

    private HeuristicAnalyzer analyzer;

    @Before
    public void setUp() {
        analyzer = new HeuristicAnalyzer();
    }

    private Gen10Subject.Builder base() {
        return Gen10Subject.builder()
                .path("/data/app/x.apk")
                .sha256("5555555555555555555555555555555555555555555555555555555555555555")
                .packageName("com.example.app")
                .signerSha256("6666666666666666666666666666666666666666666666666666666666666666")
                .sizeBytes(1024L * 1024)
                .dexHashCount(2);
    }

    @Test
    public void fullPermissionCombo_isMalicious() {
        Gen10Subject subject = base()
                .addPermission("android.permission.SEND_SMS")
                .addPermission("android.permission.BIND_ACCESSIBILITY_SERVICE")
                .addPermission("android.permission.SYSTEM_ALERT_WINDOW")
                .build();
        List<Gen10Signal> hits = analyzer.check(subject);
        assertTrue(hits.stream().anyMatch(
                s -> "heuristic:perm-combo".equals(s.source())
                        && s.severity() == Gen10Verdict.MALICIOUS));
    }

    @Test
    public void twoPermissions_isSuspicious() {
        Gen10Subject subject = base()
                .addPermission("android.permission.SEND_SMS")
                .addPermission("android.permission.SYSTEM_ALERT_WINDOW")
                .build();
        List<Gen10Signal> hits = analyzer.check(subject);
        assertTrue(hits.stream().anyMatch(
                s -> "heuristic:perm-combo".equals(s.source())
                        && s.severity() == Gen10Verdict.SUSPICIOUS));
    }

    @Test
    public void unsignedApk_isSuspicious() {
        Gen10Subject subject = base().signerSha256("").build();
        List<Gen10Signal> hits = analyzer.check(subject);
        assertTrue(hits.stream().anyMatch(
                s -> "heuristic:unsigned-apk".equals(s.source())));
    }

    @Test
    public void mimicPopularPackage_isSuspicious() {
        Gen10Subject subject = base().popularPackageMimic(true).build();
        List<Gen10Signal> hits = analyzer.check(subject);
        assertTrue(hits.stream().anyMatch(
                s -> "heuristic:mimic-popular".equals(s.source())));
    }

    @Test
    public void dexExplosion_isSuspicious() {
        Gen10Subject subject = base().dexHashCount(12).build();
        List<Gen10Signal> hits = analyzer.check(subject);
        assertTrue(hits.stream().anyMatch(
                s -> "heuristic:dex-explosion".equals(s.source())));
    }

    @Test
    public void highEntropyTokens_areDetected() {
        Gen10Subject subject = base()
                .addToken("ZmDtkzE9c2VjcmV0a2V5MTIzNDU2Nzg5")
                .addToken("QWxhZGRpbjpvcGVuIHNlc2FtZTEyMzQ1")
                .addToken("cGFzc3dvcmQ6MTIzNDU2Nzg5MGFiY2RlZg==")
                .build();
        List<Gen10Signal> hits = analyzer.check(subject);
        assertTrue(hits.stream().anyMatch(
                s -> "heuristic:token-entropy".equals(s.source())));
    }

    @Test
    public void benignSubject_producesNoSignals() {
        Gen10Subject subject = base().build();
        List<Gen10Signal> hits = analyzer.check(subject);
        assertTrue("良性样本应零信号：" + hits, hits.isEmpty());
    }

    @Test
    public void oversizedAnonymousApk_isSuspicious() {
        Gen10Subject subject = base()
                .packageName("")
                .sizeBytes(300L * 1024 * 1024)
                .build();
        List<Gen10Signal> hits = analyzer.check(subject);
        assertTrue(hits.stream().anyMatch(
                s -> "heuristic:oversized-anon".equals(s.source())));
    }

    @Test
    public void entropyDetector_flagsRandomStrings() {
        assertTrue(HeuristicAnalyzer.isHighEntropy("ZmDtkzE9c2VjcmV0a2V5MTIzNDU2Nzg5"));
        assertTrue(!HeuristicAnalyzer.isHighEntropy("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"));
    }
}
