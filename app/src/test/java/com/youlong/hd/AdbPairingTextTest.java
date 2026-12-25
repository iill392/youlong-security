// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;


public class AdbPairingTextTest {

    @Test
    public void extractsChineseWirelessDebuggingCode() {
        String text = "使用配对码配对设备 无线调试 配对码 1 2 3 4 5 6 此代码用于配对设备";
        assertEquals("123456", AdbPairingText.extractSystemCode("com.android.settings", text));
    }

    @Test
    public void extractsEnglishCode() {
        String text = "Pair device with pairing code\nWireless debugging\nPairing code 654321";
        assertEquals("654321", AdbPairingText.extractSystemCode("com.android.settings", text));
    }

    @Test
    public void ignoresOtpFromOrdinaryApp() {
        String text = "您的验证码 123456，请勿泄露。";
        assertNull(AdbPairingText.extractSystemCode("com.whatsapp", text));
    }

    @Test
    public void ignoresNonAdbSixDigitNumbersInSettings() {
        String text = "无线调试\n端口 37123\n试用码 123456";
        assertNull(AdbPairingText.extractSystemCode("com.android.settings", text));
    }

    @Test
    public void rejectsSevenDigitAndMissingCode() {
        String text = "Wireless debugging pairing code 1234567";
        assertNull(AdbPairingText.extractSystemCode("com.android.systemui", text));
        assertNull(AdbPairingText.extractSystemCode("com.android.settings", "配对 无线调试"));
    }
}
