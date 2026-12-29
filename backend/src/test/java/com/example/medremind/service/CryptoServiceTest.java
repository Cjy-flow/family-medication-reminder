package com.example.medremind.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 敏感字段 AES-256-GCM 加密的规则测试（开题「敏感字段 AES-256 加密」）。
 *
 * 这几条都是"看起来能用、实际会悄悄丢数据"的高发分支，用纯单元测试钉住：
 * - 加解密往返不能改内容（中文手机号 / 带 + 号国际号）；
 * - 历史明文必须仍可读，否则迁移后旧渠道数据全变成"未绑定"；
 * - 密钥换过之后旧密文解不开，但不能抛异常拖垮提醒列表；
 * - 已经是密文的值不能被二次加密，否则 v1:v1: 前缀越套越深。
 */
class CryptoServiceTest {

    private static final String KEY = "a-32-byte-or-longer-test-key-for-aes-256-gcm";

    @Test
    void roundTripKeepsPlaintextIntact() {
        CryptoService crypto = new CryptoService(KEY);
        for (String plain : new String[]{"13800000000", "+8613800000000", "中文内容-过敏史"}) {
            String cipher = crypto.encrypt(plain);
            assertThat(cipher).startsWith("v1:").isNotEqualTo(plain);
            assertThat(crypto.decrypt(cipher)).isEqualTo(plain);
        }
    }

    @Test
    void legacyPlaintextIsStillReadable() {
        CryptoService crypto = new CryptoService(KEY);
        assertThat(crypto.decrypt("13800000000")).isEqualTo("13800000000");
        assertThat(crypto.isEncrypted("13800000000")).isFalse();
        assertThat(crypto.decrypt(null)).isNull();
        assertThat(crypto.encrypt("")).isEmpty();
    }

    @Test
    void encryptIsIdempotentAndEmptySafe() {
        CryptoService crypto = new CryptoService(KEY);
        String once = crypto.encrypt("13800000000");
        assertThat(crypto.encrypt(once)).isEqualTo(once);
        assertThat(crypto.encrypt(null)).isNull();
        assertThat(crypto.encrypt("   ")).isEqualTo("   ");
    }

    @Test
    void differentKeyCannotDecryptAndFailsSoft() {
        String cipher = new CryptoService(KEY).encrypt("13800000000");
        CryptoService rotated = new CryptoService("another-distinct-key-for-aes-256-gcm-tests");
        // 解不开返回空串而不是抛异常：一条渠道数据坏了不该让整个提醒列表打不开
        assertThat(rotated.decrypt(cipher)).isEmpty();
        assertThat(rotated.decrypt("v1:not-valid-base64!!")).isEmpty();
    }

    @Test
    void samePlaintextProducesDifferentCiphertext() {
        // GCM 的 IV 必须每次随机；相同明文重复加密若得到相同密文，说明 IV 被固定了
        CryptoService crypto = new CryptoService(KEY);
        assertThat(crypto.encrypt("13800000000")).isNotEqualTo(crypto.encrypt("13800000000"));
    }

    @Test
    void base64KeyOfExactly32BytesIsAccepted() {
        String base64 = java.util.Base64.getEncoder().encodeToString(
            "0123456789abcdef0123456789abcdef".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        CryptoService crypto = new CryptoService(base64);
        assertThat(crypto.decrypt(crypto.encrypt("13800000000"))).isEqualTo("13800000000");
    }

    @Test void migrationReadsLegacyButWritesOnlyNewKeyAndPreservesExistingIndex() {
        var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:h2:mem:crypto_legacy;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE users(phone_hash VARCHAR(64), id_card_hash VARCHAR(64))");
        var old = new CryptoService("");
        var current = new CryptoService(KEY);
        var migration = new CryptoService(KEY, true, new org.springframework.mock.env.MockEnvironment(), jdbc);
        String phone = "13812345678";
        String oldHash = old.lookupHash(phone);
        jdbc.update("INSERT INTO users(phone_hash) VALUES (?)", oldHash);
        assertThat(migration.lookupHash(phone)).isEqualTo(oldHash);
        assertThat(migration.lookupHash("13912345678")).isEqualTo(current.lookupHash("13912345678"));
        assertThat(migration.decrypt(old.encrypt("旧档案"))).isEqualTo("旧档案");
        assertThat(current.decrypt(migration.encrypt("新档案"))).isEqualTo("新档案");
        assertThat(current.decrypt(old.encrypt("旧档案"))).isEmpty();
    }

    @Test void legacyCompatibilityCannotRunInProductionOrWithoutNewKey() {
        var env = new org.springframework.mock.env.MockEnvironment();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new CryptoService("", true, env, null))
            .isInstanceOf(IllegalStateException.class);
        env.setActiveProfiles("production");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new CryptoService(KEY, true, env, null))
            .isInstanceOf(IllegalStateException.class);
    }
}
