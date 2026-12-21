package com.inchway.server.privacy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.EnumSet;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 敏感个人信息字段加密（SRS SEC-06、OI-DB5）：使用 JDK 自带的 AES-256-GCM，每次加密生成随机 12 字节 IV，
 * 128 位认证标签，密文格式为 {@code v1:<Base64(IV || 密文含标签)>}。
 *
 * <p>说明：{@code sys_user.role} 不加密，因为 Sa-Token 鉴权和接口权限检查需要直接按角色判断，属于已知局限。
 */
@Component
public class PiiCipher {

    private static final Logger log = LoggerFactory.getLogger(PiiCipher.class);
    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final String PREFIX = "v1:";
    private static final int KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int TAG_BYTES = TAG_BITS / 8;

    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public PiiCipher(
            @Value("${inchway.pii.key:}") String configuredKey,
            @Value("${inchway.pii.key-file:${user.home}/.inchway/pii.key}") String keyFile) {
        this(resolveKeyBytes(configuredKey, keyFile));
    }

    private PiiCipher(byte[] keyBytes) {
        this.key = new SecretKeySpec(keyBytes, "AES");
    }

    /** 按配置项和密钥文件顺序解析密钥（便于单元测试验证文件生成和复用）。 */
    public static PiiCipher resolve(String configuredKey, String keyFile) {
        return new PiiCipher(resolveKeyBytes(configuredKey, keyFile));
    }

    /** 从 Base64 编码的 32 字节密钥构造实例（测试辅助）。 */
    public static PiiCipher fromBase64(String base64Key) {
        return new PiiCipher(decodeKey(base64Key, "inchway.pii.key"));
    }

    /** 加密明文；null 原样返回 null。 */
    public String encrypt(String plaintext) {
        if (plaintext == null) {
            return null;
        }
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = ByteBuffer.allocate(IV_BYTES + encrypted.length)
                    .put(iv)
                    .put(encrypted)
                    .array();
            return PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("敏感信息加密失败", e);
        }
    }

    /** 解密密文；null 原样返回 null；格式不对、密文被篡改或密钥不匹配时抛异常。 */
    public String decrypt(String ciphertext) {
        if (ciphertext == null) {
            return null;
        }
        if (!ciphertext.startsWith(PREFIX)) {
            throw new IllegalStateException("密文格式不受支持：缺少 v1: 前缀");
        }
        byte[] combined;
        try {
            combined = Base64.getDecoder().decode(ciphertext.substring(PREFIX.length()));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("密文不是合法的 Base64 编码", e);
        }
        if (combined.length < IV_BYTES + TAG_BYTES) {
            throw new IllegalStateException("密文长度不足，可能已被截断或篡改");
        }
        try {
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, combined, 0, IV_BYTES));
            byte[] plain = cipher.doFinal(combined, IV_BYTES, combined.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("敏感信息解密失败：密文已被篡改或密钥不匹配", e);
        }
    }

    private static byte[] resolveKeyBytes(String configuredKey, String keyFile) {
        if (configuredKey != null && !configuredKey.isBlank()) {
            return decodeKey(configuredKey, "配置项 inchway.pii.key（环境变量 PII_KEY）");
        }
        if (keyFile == null || keyFile.isBlank()) {
            throw new IllegalStateException("未配置 inchway.pii.key 且 inchway.pii.key-file 为空，无法初始化敏感信息加密密钥");
        }
        Path path = Path.of(keyFile.trim());
        if (Files.exists(path)) {
            return readKeyFile(path);
        }
        return generateAndSaveKeyFile(path);
    }

    private static byte[] readKeyFile(Path path) {
        String content;
        try {
            content = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("无法读取敏感信息加密密钥文件：" + path.toAbsolutePath(), e);
        }
        return decodeKey(content, "密钥文件 " + path.toAbsolutePath());
    }

    private static byte[] generateAndSaveKeyFile(Path path) {
        byte[] raw = new byte[KEY_BYTES];
        new SecureRandom().nextBytes(raw);
        String encoded = Base64.getEncoder().encodeToString(raw);
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(path, encoded + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            restrictPermissionsIfSupported(path);
            log.warn("未配置 PII_KEY，已自动生成敏感信息加密密钥并写入 {}。请备份，丢失后已加密的求助备注无法解密",
                    path.toAbsolutePath());
            return raw;
        } catch (FileAlreadyExistsException e) {
            // 并发启动时另一个进程已先写入，直接复用已有文件
            return readKeyFile(path);
        } catch (IOException e) {
            throw new IllegalStateException("无法生成敏感信息加密密钥文件：" + path.toAbsolutePath(), e);
        }
    }

    private static void restrictPermissionsIfSupported(Path path) {
        try {
            Files.setPosixFilePermissions(path, EnumSet.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows 等不支持 POSIX 权限的文件系统跳过
        }
    }

    private static byte[] decodeKey(String base64, String source) {
        if (base64 == null || base64.isBlank()) {
            throw new IllegalStateException(source + " 为空：必须是 32 字节随机数的 Base64 编码");
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(base64.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(source + " 不是合法的 Base64 编码：必须是 32 字节随机数的 Base64 编码");
        }
        if (decoded.length != KEY_BYTES) {
            throw new IllegalStateException(source + " 长度错误：解码后必须为 32 字节（AES-256），当前为 "
                    + decoded.length + " 字节");
        }
        return decoded;
    }
}
