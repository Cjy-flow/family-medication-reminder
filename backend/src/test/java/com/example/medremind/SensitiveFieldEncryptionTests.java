package com.example.medremind;

import com.example.medremind.service.CryptoService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 敏感健康字段加密的轻量测试：只验证 CryptoService 的加解密契约，
 * 不启动 Spring 上下文。仓储层的写入加密/读取解密复用这一实现，
 * 因此这里覆盖了「写入密文、读回明文、旧明文兼容」三条核心路径。
 */
class SensitiveFieldEncryptionTests {

    private final CryptoService crypto = new CryptoService("test-key-for-sensitive-field-encryption-32bytes");

    @Test
    void writesCiphertextAndReadsBackPlaintext() {
        String plain = "高血压 10 年；青霉素过敏";
        String stored = crypto.encrypt(plain);

        assertThat(stored).startsWith("v1:");
        assertThat(stored).doesNotContain(plain);
        assertThat(crypto.decrypt(stored)).isEqualTo(plain);
    }

    @Test
    void legacyPlaintextIsReturnedAsIs() {
        assertThat(crypto.decrypt("高血压 10 年")).isEqualTo("高血压 10 年");
        assertThat(crypto.encrypt("高血压 10 年")).startsWith("v1:");
    }

    @Test
    void alreadyEncryptedValueIsNotEncryptedTwice() {
        String stored = crypto.encrypt("每日 1 片");
        assertThat(crypto.encrypt(stored)).isEqualTo(stored);
        assertThat(crypto.decrypt(stored)).isEqualTo("每日 1 片");
    }

    @Test
    void corruptCiphertextFailsSoft() {
        // 密钥不一致或密文损坏时返回空串，而不是抛异常让整条列表 500
        assertThat(crypto.decrypt("v1:not-a-valid-ciphertext")).isEmpty();
    }

    @Test
    void emptyAndNullValuesStayEmpty() {
        assertThat(crypto.encrypt(null)).isNull();
        assertThat(crypto.encrypt("  ")).isEqualTo("  ");
        assertThat(crypto.decrypt(null)).isNull();
        assertThat(crypto.decrypt("")).isEmpty();
    }
}
