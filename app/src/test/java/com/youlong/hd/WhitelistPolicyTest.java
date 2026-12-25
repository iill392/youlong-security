// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Set;
import org.junit.Test;

public class WhitelistPolicyTest {
    @Test
    public void commaSeparatedWhitelistMatchesTrimmedExactPackagesOnly() {
        Set<String> wl = WhitelistPolicy.parseCsv(" com.example.one,com.example.two ,, ");
        assertTrue(WhitelistPolicy.contains(wl, "com.example.one"));
        assertTrue(WhitelistPolicy.contains(wl, " com.example.two "));
        assertFalse(WhitelistPolicy.contains(wl, "com.example.on"));
        assertFalse(WhitelistPolicy.contains(wl, "com.example.one.extra"));
        assertFalse(WhitelistPolicy.contains(wl, ""));
        assertFalse(WhitelistPolicy.contains(wl, null));
        assertTrue(WhitelistPolicy.parseCsv(null).isEmpty());
    }
}
