package cr.crc.gcc.common.crypto;

/**
 * 国密算法抽象接口（支持后续平滑切换至硬件密码机 SDF / PKCS#11 或 GmSSL / Tongsuo）。
 */
public interface CryptoProvider {

    /**
     * 生成 SM2 (sm2p256v1) 密钥对。
     */
    Sm2KeyPair generateSm2KeyPair();

    /**
     * SM2 公钥加密（C1C3C2 模式，返回 Base64）。
     */
    String sm2Encrypt(String plainText, String publicKeyBase64);

    /**
     * SM2 私钥解密（C1C3C2 模式，输入 Base64）。
     */
    String sm2Decrypt(String cipherBase64, String privateKeyBase64);

    /**
     * SM2 私钥签名（SM3 摘要 + 默认用户 ID 1234567812345678，返回 Base64）。
     */
    String sm2Sign(String data, String privateKeyBase64);

    /**
     * SM2 公钥验签。
     */
    boolean sm2Verify(String data, String signatureBase64, String publicKeyBase64);

    /**
     * 生成密码学安全随机盐（Hex 编码，默认 16 字节 / 32 个十六进制字符）。
     */
    String generateSalt();

    /**
     * 生成 SM4 128-bit 对称密钥（16 字节）。
     */
    byte[] generateSm4Key();

    /**
     * SM3 摘要（小写 64 位 Hex）。
     */
    String sm3Digest(String input);

    /**
     * SM3 加盐摘要：SM3(salt + input)（小写 64 位 Hex）。
     */
    String sm3SaltedDigest(String input, String salt);

    /**
     * SM3 链式哈希：SM3(prevHash + "|" + payload)，用于审域防篡改日志链。
     */
    String sm3ChainHash(String prevHash, String payload);

    /**
     * SM4-GCM 认证加密（返回格式：v1:&lt;ivB64&gt;:&lt;cipherWithTagB64&gt;）。
     */
    String sm4GcmEncrypt(String plainText, byte[] key, byte[] aad);

    /**
     * SM4-GCM 认证解密（若密文、IV 或 AAD 被篡改则抛出 CryptoException）。
     */
    String sm4GcmDecrypt(String cipherText, byte[] key, byte[] aad);

    /**
     * SM4-GCM + SM2 信封加密（返回格式：env-v1:&lt;wrappedDekB64&gt;:&lt;ivB64&gt;:&lt;cipherWithTagB64&gt;）。
     */
    String envelopeEncrypt(String plainText, String sm2PublicKeyBase64, byte[] aad);

    /**
     * SM4-GCM + SM2 信封解密（使用 SM2 私钥解封 DEK 后再以 SM4-GCM 认证解密）。
     */
    String envelopeDecrypt(String envelope, String sm2PrivateKeyBase64, byte[] aad);
}
