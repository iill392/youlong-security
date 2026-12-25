// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;


public class LatoolsGuardExclusionTest {
    private static String read(String relative) throws Exception {
        File f = new File(relative);
        if (!f.isFile()) f = new File("../" + relative);
        if (!f.isFile()) f = new File("app/" + relative);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    @Test
    public void latoolsIsNeitherDetectedNorDeletedWhileRealLockerArtifactsRemain() throws Exception {
        String contentDb = read("app/src/main/java/com/youlong/hd/VirusContentDb.java");
        String scanner = read("app/src/main/java/com/youlong/hd/VirusAutoScanner.java");
        String selfDefense = read("app/src/main/res/raw/self_defense_script");
        assertFalse("latools must not be a built-in virus token",
                contentDb.toLowerCase().contains("latools"));
        assertFalse("latools directory must not be removed",
                scanner.toLowerCase().contains("latools"));
        assertFalse("latools artifacts must not be touched by self defense",
                selfDefense.toLowerCase().contains("latools"));
        assertTrue(scanner.contains("/data/local/tmp/miozhi_ball"));
        assertTrue(selfDefense.contains("/data/local/tmp/miozhi_ball"));
    }
}
