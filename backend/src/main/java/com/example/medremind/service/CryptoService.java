package com.example.medremind.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 敏感字段加密（AES-256-GCM）。
 *
 * 设计取舍：
 * - 用 GCM 而不是 CBC：GCM 自带完整性校验，密文被改动会在解密时直接失败，
 *   不会像 CBC 那样悄悄解出一段错误明文；
 * - 密文带 `v1:` 前缀：历史明文没有前缀，读取时按明文返回，
 *   下一次写入自动转成密文，因此迁移不需要一次性刷全表，也不会出现"旧数据打不开"；
 * - 密钥只从环境变量 APP_CRYPTO_KEY 读取，不写进仓库。未配置时使用开发默认值并告警，
 *   保证本地演示能启动，但生产部署必须覆盖。
 */
@Service
public class CryptoService {

    private static final Logger log = LoggerFactory.getLogger(CryptoService.class);
    private static final String PREFIX = "v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final String DEV_KEY = "medremind-local-development-key-do-not-use-in-production";

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public CryptoService(@Value("${app.crypto.key:}") String configured) {
        byte[] material;
        if (configured == null || configured.isBlank()) {
            log.warn("未配置 APP_CRYPTO_KEY，敏感字段使用开发默认密钥；部署前必须设置至少 32 字符的随机值");
            material = sha256(DEV_KEY);
        } else {
            material = decodeKey(configured);
        }
        this.key = new SecretKeySpec(material, "AES");
    }

    /** 加密；已是密文或空值时原样返回，避免重复加密 */
    public String encrypt(String plain) {
        if (plain == null || plain.isBlank() || isEncrypted(plain)) return plain;
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (Exception failure) {
            throw new IllegalStateException("敏感字段加密失败", failure);
        }
    }

    /** 解密；没有 v1: 前缀视为历史明文，直接返回 */
    public String decrypt(String stored) {
        if (stored == null || stored.isBlank() || !isEncrypted(stored)) return stored;
        try {
            byte[] combined = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            if (combined.length <= IV_BYTES) throw new IllegalArgumentException("ciphertext too short");
            byte[] iv = new byte[IV_BYTES];
            System.arraycopy(combined, 0, iv, 0, IV_BYTES);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] plain = cipher.doFinal(combined, IV_BYTES, combined.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception failure) {
            /*
             * 解不开时返回空串而不是抛异常：
             * 密钥换过、密文损坏都可能发生，一条渠道数据坏了不该让整个提醒列表打不开。
             * 调用方拿到空串会显示"未绑定手机号"，用户重新验证即可覆盖。
             */
            log.warn("敏感字段解密失败，按未配置处理：{}", failure.getClass().getSimpleName());
            return "";
        }
    }

    public boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    /**
     * 敏感字段的等值查找列（HMAC-SHA256）。
     *
     * AES-GCM 每次加密都换随机 IV，同一个手机号两次加密得到的密文不同，
     * 因此不能直接对密文做 = 查询，也不能给密文加唯一索引。
     * 这里用同一把密钥做 HMAC：同一个值永远得到同一串十六进制，
     * 既能做唯一约束与等值查询，又不像裸 SHA-256 那样可以被彩虹表反查。
     *
     * 换 APP_CRYPTO_KEY 后旧查找列会全部失配，属于预期行为：
     * 部署时换密钥需要同时重置登录手机号绑定或重新认证。
     */
    public String lookupHash(String value) {
        if (value == null) return null;
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getEncoded(), "HmacSHA256"));
            return java.util.HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException("敏感字段查找列计算失败", failure);
        }
    }

    private static byte[] decodeKey(String configured) {
        String value = configured.trim();
        try {
            byte[] decoded = Base64.getDecoder().decode(value);
            if (decoded.length == 32) return decoded;
        } catch (IllegalArgumentException ignored) {
            // 不是 Base64，按口令处理
        }
        return sha256(value);
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception failure) {
            throw new IllegalStateException("无法初始化加密密钥", failure);
        }
    }
}
