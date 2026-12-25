// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;


public class ShakeCustomBoundGuardTest {
    private static String read(String path) throws Exception {
        File f = new File(path);
        if (!f.isFile()) f = new File("app/" + path);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    @Test
    public void shakeCustomThresholdUpperBoundIs41AcrossNativeAndWeb() throws Exception {
        String service = read("src/main/java/com/youlong/hd/ProtectService.java");
        assertTrue(service.contains("SHAKE_CUSTOM_MAX = 41f"));
        String html = read("src/main/assets/index.html");
        assertTrue(html.contains("SHAKE_CUSTOM_MAX = 41"));
        assertTrue(html.contains("min=\"5\" max=\"41\""));
        assertTrue(html.contains("力度值（5–41）"));
    }
}
