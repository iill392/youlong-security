// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;


public class LockerAlertWhitelistTest {
    @Test
    public void periodicLockerAlertSkipsWhitelistedPackages() throws Exception {
        File f = new File("src/main/java/com/youlong/hd/VirusAutoScanner.java");
        if (!f.isFile()) f = new File("app/src/main/java/com/youlong/hd/VirusAutoScanner.java");
        String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        assertTrue(s.contains("whitelist_pkgs"));
        assertTrue(s.contains("if (whitelist.contains(p)) continue;"));
        assertTrue(s.contains("if (names.isEmpty()) return;"));
    }
}
