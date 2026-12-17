package cr.crc.gcc.common.crypto;

/**
 * SM2 密钥对（Base64 编码，公钥为未压缩 EC 点，私钥为定长或无符号标量字节）。
 */
public record Sm2KeyPair(String publicKeyBase64, String privateKeyBase64) {
}
