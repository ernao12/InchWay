package com.inchway.server.privacy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link PiiCipher} 单元测试：往返、随机 IV、防篡改、null 处理、密钥文件生成/复用与非法密钥拒绝。 */
class PiiCipherTest {

    // 测试专用固定密钥（32 字节），只在测试代码里出现，不打印
    private static final String KEY_A = Base64.getEncoder()
            .encodeToString("unit-test-aes-256-gcm-key-alpha!".getBytes(StandardCharsets.UTF_8));
    private static final String KEY_B = Base64.getEncoder()
            .encodeToString("unit-test-aes-256-gcm-key-bravo!".getBytes(StandardCharsets.UTF_8));

    @Test
    @DisplayName("中文能原样往返，同一明文两次加密结果不同，null 原样返回")
    void roundTripRandomIvAndNull() {
        PiiCipher cipher = PiiCipher.fromBase64(KEY_A);
        String plain = "我在花庄站 A 口附近，导盲犬在身边，需要引导过斑马线（请打铃）";

        String c1 = cipher.encrypt(plain);
        String c2 = cipher.encrypt(plain);

        assertTrue(c1.startsWith("v1:"));
        assertTrue(c2.startsWith("v1:"));
        assertNotEquals(c1, c2, "每次加密使用随机 12 字节 IV，密文应不同");
        assertEquals(plain, cipher.decrypt(c1));
        assertEquals(plain, cipher.decrypt(c2));
        assertEquals("", cipher.decrypt(cipher.encrypt("")));
        assertNull(cipher.encrypt(null));
        assertNull(cipher.decrypt(null));
    }

    @Test
    @DisplayName("改动密文、缺前缀或换错密钥解密时抛异常")
    void tamperAndWrongKeyFail() {
        PiiCipher a = PiiCipher.fromBase64(KEY_A);
        PiiCipher b = PiiCipher.fromBase64(KEY_B);
        String enc = a.encrypt("轮椅卡在坡道口，麻烦帮推一下");

        assertThrows(IllegalStateException.class, () -> b.decrypt(enc), "换错密钥必须报错");

        byte[] raw = Base64.getDecoder().decode(enc.substring("v1:".length()));
        raw[raw.length - 1] ^= 0x01;
        String tampered = "v1:" + Base64.getEncoder().encodeToString(raw);
        assertThrows(IllegalStateException.class, () -> a.decrypt(tampered), "篡改认证标签或密文必须报错");

        assertThrows(IllegalStateException.class, () -> a.decrypt("not-prefixed"));
        assertThrows(IllegalStateException.class, () -> a.decrypt("v1:!!!invalid-base64!!!"));
        assertThrows(IllegalStateException.class, () -> a.decrypt("v1:" + Base64.getEncoder().encodeToString(new byte[10])));
    }

    @Test
    @DisplayName("密钥文件不存在时自动生成，已存在时复用同一把密钥")
    void keyFileGenerateAndReuse(@TempDir Path dir) throws Exception {
        Path keyFile = dir.resolve("nested/pii.key");
        PiiCipher first = PiiCipher.resolve("", keyFile.toString());
        assertTrue(Files.isRegularFile(keyFile));
        long size = Files.size(keyFile);
        assertTrue(size >= 44, "写入的 Base64 密钥文件不应为空");

        String enc = first.encrypt("旧密钥文件生成的密文");
        PiiCipher second = PiiCipher.resolve("   ", keyFile.toString());
        assertEquals("旧密钥文件生成的密文", second.decrypt(enc), "复用同一密钥文件应能解密");
    }

    @Test
    @DisplayName("密钥长度不对或不是合法 Base64 时初始化失败")
    void invalidKeyLengthFailsStartup(@TempDir Path dir) throws Exception {
        String shortKey = Base64.getEncoder().encodeToString("too-short-16byte".getBytes(StandardCharsets.UTF_8));
        IllegalStateException shortErr = assertThrows(IllegalStateException.class,
                () -> PiiCipher.resolve(shortKey, dir.resolve("unused.key").toString()));
        assertTrue(shortErr.getMessage().contains("32 字节"), shortErr.getMessage());

        assertThrows(IllegalStateException.class,
                () -> PiiCipher.resolve("%%%not-base64%%%", dir.resolve("unused.key").toString()));

        Path badFile = dir.resolve("bad.key");
        Files.writeString(badFile, shortKey, StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> PiiCipher.resolve("", badFile.toString()));
    }
}
