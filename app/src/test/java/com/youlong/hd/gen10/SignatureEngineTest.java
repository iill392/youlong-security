package com.youlong.hd.gen10;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.List;

/**
 * 签名引擎单测：四层递进匹配 + 布隆预过滤正确性 + fail-closed 输入校验。
 */
public class SignatureEngineTest {

    private static final String MAL_SHA = "1111111111111111111111111111111111111111111111111111111111111111";
    private static final String BENIGN_SHA = "2222222222222222222222222222222222222222222222222222222222222222";
    private static final String BAD_SIGNER = "3333333333333333333333333333333333333333333333333333333333333333";

    private SignatureEngine engine;

    @Before
    public void setUp() {
        engine = new SignatureEngine();
    }

    private Gen10Subject subjectWith(String sha, String signer) {
        return Gen10Subject.builder()
                .path("/data/app/x.apk")
                .sha256(sha)
                .packageName("com.example.app")
                .signerSha256(signer)
                .build();
    }

    @Test
    public void exactHashBlacklistHit_producesMaliciousSignal() {
        engine.addHashBlacklist(MAL_SHA, "ransomware");
        List<Gen10Signal> hits = engine.check(subjectWith(MAL_SHA, ""));
        assertEquals(1, hits.size());
        Gen10Signal s = hits.get(0);
        assertEquals("blacklist:sha256", s.source());
        assertEquals(Gen10Verdict.MALICIOUS, s.severity());
        assertEquals(1.0f, s.confidence(), 0.0001f);
        assertTrue(s.message().contains("ransomware"));
    }

    @Test
    public void benignHash_producesNoHits() {
        engine.addHashBlacklist(MAL_SHA, "ransomware");
        List<Gen10Signal> hits = engine.check(subjectWith(BENIGN_SHA, ""));
        assertTrue("未注册哈希应零命中", hits.isEmpty());
    }

    @Test
    public void signerReputation_producesReputationSignal() {
        engine.addSignerReputation(BAD_SIGNER, Gen10Verdict.SUSPICIOUS);
        List<Gen10Signal> hits = engine.check(subjectWith(BENIGN_SHA, BAD_SIGNER));
        assertEquals(1, hits.size());
        assertEquals("reputation:signer", hits.get(0).source());
        assertEquals(Gen10Verdict.SUSPICIOUS, hits.get(0).severity());
    }

    @Test
    public void wildcardTokenRule_matchesEmbeddedToken() {
        engine.addTokenRule(new SignatureEngine.TokenRule(
                "bank-verify", "com.bank.*.verify", Gen10Verdict.MALICIOUS, "银行木马验证特征"));
        Gen10Subject subject = Gen10Subject.builder()
                .path("/data/app/x.apk")
                .sha256(BENIGN_SHA)
                .addToken("prefix.com.bank.trojan.verify.suffix")
                .build();
        List<Gen10Signal> hits = engine.check(subject);
        assertEquals(1, hits.size());
        assertEquals("token:bank-verify", hits.get(0).source());
        assertEquals(Gen10Verdict.MALICIOUS, hits.get(0).severity());
    }

    @Test
    public void tokenRule_caseInsensitive() {
        engine.addTokenRule(new SignatureEngine.TokenRule(
                "case-rule", "FREE*VIP", Gen10Verdict.SUSPICIOUS, "免费会员诱饵"));
        Gen10Subject subject = Gen10Subject.builder()
                .path("/data/app/x.apk")
                .sha256(BENIGN_SHA)
                .addToken("unlock_free_premium_vip_now")
                .build();
        List<Gen10Signal> hits = engine.check(subject);
        assertEquals(1, hits.size());
    }

    @Test
    public void allowlistHash_producesCleanPositiveEvidence() {
        engine.addAllowlist(BENIGN_SHA);
        List<Gen10Signal> hits = engine.check(subjectWith(BENIGN_SHA, ""));
        assertEquals(1, hits.size());
        assertEquals("allowlist:sha256", hits.get(0).source());
        assertEquals(Gen10Verdict.CLEAN, hits.get(0).severity());
        assertEquals(1.0f, hits.get(0).confidence(), 0.0001f);
    }

    @Test(expected = IllegalArgumentException.class)
    public void invalidSha256_isRejected() {
        engine.addHashBlacklist("not-a-hash", "family");
    }

    @Test
    public void bloomPrefilter_neverFalseNegatives() {
        // 布隆过滤器允许假阳性（后续精确查询兜底），但绝不允许假阴性
        SignatureEngine e = new SignatureEngine();
        String sha = "4444444444444444444444444444444444444444444444444444444444444444";
        e.addHashBlacklist(sha, "family-x");
        assertFalse("已注册哈希必须能通过预过滤", e.check(subjectWith(sha, "")).isEmpty());
    }
}
