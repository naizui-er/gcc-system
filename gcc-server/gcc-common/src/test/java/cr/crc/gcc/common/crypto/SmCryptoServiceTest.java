package cr.crc.gcc.common.crypto;

import cr.crc.gcc.common.exception.CryptoException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SmCryptoServiceTest {

    private CryptoProvider crypto;

    @BeforeEach
    void setUp() {
        crypto = new SmCryptoService();
    }

    @Test
    @DisplayName("SM2 加解密正常往返与错误私钥/篡改密文检测")
    void sm2EncryptDecryptAndTamperDetection() {
        Sm2KeyPair keyPair = crypto.generateSm2KeyPair();
        Sm2KeyPair otherKeyPair = crypto.generateSm2KeyPair();
        String plain = "GCC-国密敏感凭据-S3cr3t!";

        String cipher = crypto.sm2Encrypt(plain, keyPair.publicKeyBase64());
        assertNotEquals(plain, cipher);
        assertEquals(plain, crypto.sm2Decrypt(cipher, keyPair.privateKeyBase64()));

        // 错误私钥解密必须失败
        assertThrows(CryptoException.class,
                () -> crypto.sm2Decrypt(cipher, otherKeyPair.privateKeyBase64()));

        // 篡改密文任意字节必须失败
        byte[] raw = Base64.getDecoder().decode(cipher);
        raw[raw.length - 1] ^= 0x01;
        String tampered = Base64.getEncoder().encodeToString(raw);
        assertThrows(CryptoException.class,
                () -> crypto.sm2Decrypt(tampered, keyPair.privateKeyBase64()));
    }

    @Test
    @DisplayName("SM2 签名验签与消息篡改/公钥不匹配检测")
    void sm2SignVerifyAndTamperDetection() {
        Sm2KeyPair keyPair = crypto.generateSm2KeyPair();
        Sm2KeyPair otherKeyPair = crypto.generateSm2KeyPair();
        String payload = "{\"ticketId\":\"ECC-2026-001\",\"action\":\"restart_service\"}";

        String signature = crypto.sm2Sign(payload, keyPair.privateKeyBase64());
        assertTrue(crypto.sm2Verify(payload, signature, keyPair.publicKeyBase64()));

        // 消息被篡改
        assertFalse(crypto.sm2Verify(payload + " ", signature, keyPair.publicKeyBase64()));
        // 公钥不匹配
        assertFalse(crypto.sm2Verify(payload, signature, otherKeyPair.publicKeyBase64()));
        // 签名格式非法
        assertFalse(crypto.sm2Verify(payload, "not-a-valid-signature", keyPair.publicKeyBase64()));
    }

    @Test
    @DisplayName("SM3 摘要、加盐摘要与链式哈希篡改检测")
    void sm3DigestSaltedAndChainHash() {
        String plain = "Admin@2026";
        String salt = crypto.generateSalt();
        String digest1 = crypto.sm3SaltedDigest(plain, salt);
        String digest2 = crypto.sm3SaltedDigest(plain, salt);
        String digestOtherSalt = crypto.sm3SaltedDigest(plain, crypto.generateSalt());

        assertEquals(64, digest1.length());
        assertEquals(digest1, digest2);
        assertNotEquals(digest1, digestOtherSalt);

        // 审计链连续哈希验证
        String genesis = "0".repeat(64);
        String h1 = crypto.sm3ChainHash(genesis, "audit-record-1");
        String h2 = crypto.sm3ChainHash(h1, "audit-record-2");
        String h3 = crypto.sm3ChainHash(h2, "audit-record-3");

        // 篡改中间记录后链尾哈希必然不同
        String h2Tampered = crypto.sm3ChainHash(h1, "audit-record-2-tampered");
        String h3Tampered = crypto.sm3ChainHash(h2Tampered, "audit-record-3");
        assertNotEquals(h3, h3Tampered);
    }

    @Test
    @DisplayName("SM4-GCM 认证加解密与密文/IV/AAD 篡改检测")
    void sm4GcmEncryptDecryptAndTamperDetection() {
        byte[] key = crypto.generateSm4Key();
        byte[] aad = "sys_credentials:cred-001".getBytes(StandardCharsets.UTF_8);
        String secret = "ssh-private-key-content-mock";

        String cipher = crypto.sm4GcmEncrypt(secret, key, aad);
        assertTrue(cipher.startsWith("v1:"));
        assertEquals(secret, crypto.sm4GcmDecrypt(cipher, key, aad));

        String[] parts = cipher.split(":");
        // 篡改 AAD
        byte[] wrongAad = "sys_credentials:cred-002".getBytes(StandardCharsets.UTF_8);
        assertThrows(CryptoException.class, () -> crypto.sm4GcmDecrypt(cipher, key, wrongAad));

        // 篡改 IV
        byte[] iv = Base64.getDecoder().decode(parts[1]);
        iv[0] ^= 0x55;
        String tamperedIv = parts[0] + ":" + Base64.getEncoder().encodeToString(iv) + ":" + parts[2];
        assertThrows(CryptoException.class, () -> crypto.sm4GcmDecrypt(tamperedIv, key, aad));

        // 篡改密文 / GCM Tag
        byte[] body = Base64.getDecoder().decode(parts[2]);
        body[body.length - 1] ^= (byte) 0xFF;
        String tamperedBody = parts[0] + ":" + parts[1] + ":" + Base64.getEncoder().encodeToString(body);
        assertThrows(CryptoException.class, () -> crypto.sm4GcmDecrypt(tamperedBody, key, aad));

        // 错误密钥长度
        assertThrows(CryptoException.class, () -> crypto.sm4GcmEncrypt(secret, new byte[8], aad));
    }

    @Test
    @DisplayName("SM4-GCM + SM2 信封加解密与防篡改检测")
    void envelopeEncryptDecryptAndTamperDetection() {
        Sm2KeyPair keyPair = crypto.generateSm2KeyPair();
        Sm2KeyPair wrongKeyPair = crypto.generateSm2KeyPair();
        byte[] aad = "grid:GRD-SH-01".getBytes(StandardCharsets.UTF_8);
        String plain = "IPMI_PASSWORD=SuperSecretValue#2026";

        String envelope = crypto.envelopeEncrypt(plain, keyPair.publicKeyBase64(), aad);
        assertTrue(envelope.startsWith("env-v1:"));
        assertEquals(plain, crypto.envelopeDecrypt(envelope, keyPair.privateKeyBase64(), aad));

        // 错误 SM2 私钥解封失败
        assertThrows(CryptoException.class,
                () -> crypto.envelopeDecrypt(envelope, wrongKeyPair.privateKeyBase64(), aad));

        // 篡改信封数据密文
        String[] parts = envelope.split(":");
        byte[] ct = Base64.getDecoder().decode(parts[3]);
        ct[0] ^= 0x01;
        String tamperedCt = parts[0] + ":" + parts[1] + ":" + parts[2] + ":" + Base64.getEncoder().encodeToString(ct);
        assertThrows(CryptoException.class,
                () -> crypto.envelopeDecrypt(tamperedCt, keyPair.privateKeyBase64(), aad));

        // 篡改信封 AAD
        assertThrows(CryptoException.class,
                () -> crypto.envelopeDecrypt(envelope, keyPair.privateKeyBase64(), "grid:OTHER".getBytes(StandardCharsets.UTF_8)));
    }
}
