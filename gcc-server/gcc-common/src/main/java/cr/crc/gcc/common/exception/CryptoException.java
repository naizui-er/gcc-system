package cr.crc.gcc.common.exception;

/**
 * 国密算法加解密、签名验签或密文篡改检测异常。
 */
public class CryptoException extends BusinessException {

    public CryptoException(String message) {
        super(EccReasonCode.ERR_CRYPTO_FAILURE, message);
    }

    public CryptoException(String message, Throwable cause) {
        super(EccReasonCode.ERR_CRYPTO_FAILURE, message, cause);
    }
}
