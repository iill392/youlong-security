package com.youlong.hd.gen10;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * Gen-10 判定管线单测：铁律回归 + 确定性。
 *
 * <p>覆盖三条 fail-closed 铁律、哈希直击短路、白名单正向证据、
 * 引擎异常降级、以及「同输入恒同输出」的审计可复现性。
 */
public class Gen10PipelineTest {

    private static final String BAD_SHA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String GOOD_SHA = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String GOOD_SIGNER = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";

    private SignatureEngine signatureEngine;
    private Gen10Pipeline pipeline;

    @Before
    public void setUp() {
        signatureEngine = new SignatureEngine();
        signatureEngine.addHashBlacklist(BAD_SHA, "banking-trojan");
        signatureEngine.addAllowlist(GOOD_SHA);
        signatureEngine.addAllowlist(GOOD_SIGNER);
        pipeline = new Gen10Pipeline(
                signatureEngine, new HeuristicAnalyzer(), new MlRiskScorer(), new ArrayList<>(), "test-pack-v1");
    }

    private Gen10Subject.Builder baseSubject(String sha) {
        return Gen10Subject.builder()
                .path("/data/app/sample.apk")
                .sha256(sha)
                .packageName("com.example.app")
                .signerSha256(GOOD_SIGNER)
                .sizeBytes(5L * 1024 * 1024)
                .dexHashCount(2);
    }

    @Test
    public void hashBlacklistHit_isMaliciousWithHighConfidence() {
        Gen10Report report = pipeline.scan(baseSubject(BAD_SHA).build());
        assertEquals(Gen10Verdict.MALICIOUS, report.verdict());
        assertTrue("黑名单直击置信度应 ≥90：" + report.confidence(),
                report.confidence() >= 90);
        assertEquals("banking-trojan", report.family());
        assertTrue(report.fusedScore() >= 70);
        // 理由链必须包含黑名单信号
        assertTrue(report.signals().stream().anyMatch(s -> "blacklist:sha256".equals(s.source())));
    }

    @Test
    public void allowlistHash_isCleanWithPositiveEvidence() {
        Gen10Report report = pipeline.scan(baseSubject(GOOD_SHA).build());
        assertEquals(Gen10Verdict.CLEAN, report.verdict());
        assertTrue("白名单正向证据置信度应 ≥85：" + report.confidence(),
                report.confidence() >= 85);
        assertTrue(report.signals().stream().anyMatch(s -> "allowlist:sha256".equals(s.source())));
    }

    @Test
    public void noPositiveEvidence_isUnknownNotClean() {
        // 无白名单、无风险特征：铁律 2 —— 不得静默放行
        Gen10Subject subject = Gen10Subject.builder()
                .path("/data/app/unknown.apk")
                .sha256("dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd")
                .packageName("com.unknown.vendor")
                .signerSha256("eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee")
                .sizeBytes(1024L)
                .dexHashCount(1)
                .build();
        Gen10Report report = pipeline.scan(subject);
        assertEquals(Gen10Verdict.UNKNOWN, report.verdict());
        assertTrue(report.signals().stream().anyMatch(s -> "pipeline".equals(s.source())));
    }

    @Test
    public void engineFailure_degradesToUnknownNeverClean() {
        // 铁律 1：引擎异常 → UNKNOWN
        Gen10Pipeline.ExternalEngine failing = new Gen10Pipeline.ExternalEngine() {
            @Override
            public String name() {
                return "cloud";
            }

            @Override
            public float weight() {
                return 0.95f;
            }

            @Override
            public List<Gen10Signal> check(Gen10Subject subject) {
                throw new IllegalStateException("network unreachable");
            }
        };
        Gen10Pipeline p = new Gen10Pipeline(
                new SignatureEngine(), new HeuristicAnalyzer(), new MlRiskScorer(),
                List.of(failing), "test-pack-v1");
        Gen10Report report = p.scan(Gen10Subject.builder()
                .path("/x.apk")
                .sha256("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff")
                .signerSha256("abababababababababababababababababababababababababababababababab")
                .packageName("com.example.neutral")
                .build());
        assertEquals(Gen10Verdict.UNKNOWN, report.verdict());
        assertTrue(report.signals().stream().anyMatch(
                s -> "engine-error:cloud".equals(s.source())));
        assertTrue("引擎异常应降低置信度", report.confidence() <= 35);
    }

    @Test
    public void highRiskPermissionCombo_isSuspicious() {
        Gen10Subject subject = baseSubject("1234567890abcdef1234567890abcdef1234567890abcdef1234567890abcdef")
                .signerSha256("9999999999999999999999999999999999999999999999999999999999999999")
                .addPermission("android.permission.SEND_SMS")
                .addPermission("android.permission.BIND_ACCESSIBILITY_SERVICE")
                .build();
        Gen10Report report = pipeline.scan(subject);
        assertTrue("高危权限组合至少应为 SUSPICIOUS，实际=" + report.verdict(),
                report.verdict().severityWeight() >= Gen10Verdict.SUSPICIOUS.severityWeight());
    }

    @Test
    public void scan_isDeterministic() {
        Gen10Subject subject = baseSubject(BAD_SHA)
                .addToken("com.bank.update.verify")
                .build();
        Gen10Report r1 = pipeline.scan(subject);
        Gen10Report r2 = pipeline.scan(subject);
        assertEquals(r1.verdict(), r2.verdict());
        assertEquals(r1.confidence(), r2.confidence());
        assertEquals(r1.fusedScore(), r2.fusedScore());
        assertEquals(r1.engineScores(), r2.engineScores());
        assertEquals(r1.family(), r2.family());
    }

    @Test
    public void reportCarriesSignaturePackVersion() {
        Gen10Report report = pipeline.scan(baseSubject(GOOD_SHA).build());
        assertEquals("test-pack-v1", report.signaturePackVersion());
    }
}
