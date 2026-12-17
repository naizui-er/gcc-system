package cr.crc.gcc.common.crypto;

import cr.crc.gcc.common.exception.CryptoException;
import org.bouncycastle.asn1.gm.GMNamedCurves;
import org.bouncycastle.asn1.x9.X9ECParameters;
import org.bouncycastle.crypto.AsymmetricCipherKeyPair;
import org.bouncycastle.crypto.CipherParameters;
import org.bouncycastle.crypto.InvalidCipherTextException;
import org.bouncycastle.crypto.digests.SM3Digest;
import org.bouncycastle.crypto.engines.SM2Engine;
import org.bouncycastle.crypto.engines.SM4Engine;
import org.bouncycastle.crypto.generators.ECKeyPairGenerator;
import org.bouncycastle.crypto.modes.GCMBlockCipher;
import org.bouncycastle.crypto.params.AEADParameters;
import org.bouncycastle.crypto.params.ECDomainParameters;
import org.bouncycastle.crypto.params.ECKeyGenerationParameters;
import org.bouncycastle.crypto.params.ECPrivateKeyParameters;
import org.bouncycastle.crypto.params.ECPublicKeyParameters;
import org.bouncycastle.crypto.params.KeyParameter;
import org.bouncycastle.crypto.params.ParametersWithID;
import org.bouncycastle.crypto.params.ParametersWithRandom;
import org.bouncycastle.crypto.signers.SM2Signer;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.math.ec.ECPoint;
import org.bouncycastle.util.BigIntegers;
import org.bouncycastle.util.encoders.Hex;
import org.springframework.stereotype.Service;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.Security;
import java.util.Base64;
import java.util.Objects;

/**
 * 基于 BouncyCastle 的国密算法默认软件实现：
 * <ul>
 *     <li>SM2：sm2p256v1，C1C3C2 加解密，SM3 摘要签名/验签</li>
 *     <li>SM3：无盐摘要、加盐摘要、防篡改链式哈希</li>
 *     <li>SM4-GCM：128-bit 密钥、96-bit 随机 IV、128-bit Auth Tag，支持 AAD 与信封加密</li>
 * </ul>
 */
@Service
public class SmCryptoService implements CryptoProvider {

    private static final String CURVE_NAME = "sm2p256v1";
    private static final byte[] DEFAULT_SM2_USER_ID = "1234567812345678".getBytes(StandardCharsets.UTF_8);
    private static final int SM4_KEY_BYTES = 16;
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final int DEFAULT_SALT_BYTES = 16;
    private static final String SM4_PREFIX = "v1";
    private static final String ENVELOPE_PREFIX = "env-v1";

    private static final ECDomainParameters SM2_DOMAIN_PARAMS;

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
        X9ECParameters ecParams = GMNamedCurves.getByName(CURVE_NAME);
        SM2_DOMAIN_PARAMS = new ECDomainParameters(
                ecParams.getCurve(),
                ecParams.getG(),
                ecParams.getN(),
                ecParams.getH()
        );
    }

    private final SecureRandom secureRandom = new SecureRandom();

    @Override
    public Sm2KeyPair generateSm2KeyPair() {
        ECKeyPairGenerator generator = new ECKeyPairGenerator();
        generator.init(new ECKeyGenerationParameters(SM2_DOMAIN_PARAMS, secureRandom));
        AsymmetricCipherKeyPair keyPair = generator.generateKeyPair();

        ECPublicKeyParameters pub = (ECPublicKeyParameters) keyPair.getPublic();
        ECPrivateKeyParameters priv = (ECPrivateKeyParameters) keyPair.getPrivate();

        String pubB64 = Base64.getEncoder().encodeToString(pub.getQ().getEncoded(false));
        String privB64 = Base64.getEncoder().encodeToString(BigIntegers.asUnsignedByteArray(32, priv.getD()));
        return new Sm2KeyPair(pubB64, privB64);
    }

    @Override
    public String sm2Encrypt(String plainText, String publicKeyBase64) {
        Objects.requireNonNull(plainText, "plainText must not be null");
        byte[] cipher = sm2EncryptBytes(plainText.getBytes(StandardCharsets.UTF_8), publicKeyBase64);
        return Base64.getEncoder().encodeToString(cipher);
    }

    @Override
    public String sm2Decrypt(String cipherBase64, String privateKeyBase64) {
        Objects.requireNonNull(cipherBase64, "cipherBase64 must not be null");
        try {
            byte[] cipherBytes = Base64.getDecoder().decode(cipherBase64);
            byte[] plainBytes = sm2DecryptBytes(cipherBytes, privateKeyBase64);
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new CryptoException("SM2 密文 Base64 解码失败", e);
        }
    }

    @Override
    public String sm2Sign(String data, String privateKeyBase64) {
        Objects.requireNonNull(data, "data must not be null");
        try {
            ECPrivateKeyParameters privKey = parsePrivateKey(privateKeyBase64);
            SM2Signer signer = new SM2Signer(new SM3Digest());
            CipherParameters params = new ParametersWithID(
                    new ParametersWithRandom(privKey, secureRandom),
                    DEFAULT_SM2_USER_ID
            );
            signer.init(true, params);
            byte[] msg = data.getBytes(StandardCharsets.UTF_8);
            signer.update(msg, 0, msg.length);
            return Base64.getEncoder().encodeToString(signer.generateSignature());
        } catch (CryptoException e) {
            throw e;
        } catch (Exception e) {
            throw new CryptoException("SM2 签名失败", e);
        }
    }

    @Override
    public boolean sm2Verify(String data, String signatureBase64, String publicKeyBase64) {
        if (data == null || signatureBase64 == null || publicKeyBase64 == null) {
            return false;
        }
        try {
            ECPublicKeyParameters pubKey = parsePublicKey(publicKeyBase64);
            byte[] signature = Base64.getDecoder().decode(signatureBase64);
            SM2Signer signer = new SM2Signer(new SM3Digest());
            signer.init(false, new ParametersWithID(pubKey, DEFAULT_SM2_USER_ID));
            byte[] msg = data.getBytes(StandardCharsets.UTF_8);
            signer.update(msg, 0, msg.length);
            return signer.verifySignature(signature);
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public String generateSalt() {
        byte[] salt = new byte[DEFAULT_SALT_BYTES];
        secureRandom.nextBytes(salt);
        return Hex.toHexString(salt);
    }

    @Override
    public byte[] generateSm4Key() {
        byte[] key = new byte[SM4_KEY_BYTES];
        secureRandom.nextBytes(key);
        return key;
    }

    @Override
    public String sm3Digest(String input) {
        Objects.requireNonNull(input, "input must not be null");
        SM3Digest digest = new SM3Digest();
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        digest.update(bytes, 0, bytes.length);
        byte[] out = new byte[digest.getDigestSize()];
        digest.doFinal(out, 0);
        return Hex.toHexString(out);
    }

    @Override
    public String sm3SaltedDigest(String input, String salt) {
        Objects.requireNonNull(input, "input must not be null");
        Objects.requireNonNull(salt, "salt must not be null");
        return sm3Digest(salt + input);
    }

    @Override
    public String sm3ChainHash(String prevHash, String payload) {
        String safePrev = prevHash == null ? "" : prevHash;
        String safePayload = payload == null ? "" : payload;
        return sm3Digest(safePrev + "|" + safePayload);
    }

    @Override
    public String sm4GcmEncrypt(String plainText, byte[] key, byte[] aad) {
        Objects.requireNonNull(plainText, "plainText must not be null");
        validateSm4Key(key);
        byte[] iv = new byte[GCM_IV_BYTES];
        secureRandom.nextBytes(iv);
        byte[] cipherWithTag = processGcm(true, key, iv, aad, plainText.getBytes(StandardCharsets.UTF_8));
        return SM4_PREFIX + ":"
                + Base64.getEncoder().encodeToString(iv) + ":"
                + Base64.getEncoder().encodeToString(cipherWithTag);
    }

    @Override
    public String sm4GcmDecrypt(String cipherText, byte[] key, byte[] aad) {
        Objects.requireNonNull(cipherText, "cipherText must not be null");
        validateSm4Key(key);
        String[] parts = cipherText.split(":", -1);
        if (parts.length != 3 || !SM4_PREFIX.equals(parts[0])) {
            throw new CryptoException("SM4-GCM 密文格式非法，期望 v1:<iv>:<cipherWithTag>");
        }
        try {
            byte[] iv = Base64.getDecoder().decode(parts[1]);
            byte[] cipherWithTag = Base64.getDecoder().decode(parts[2]);
            byte[] plain = processGcm(false, key, iv, aad, cipherWithTag);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new CryptoException("SM4-GCM 密文 Base64 解码失败", e);
        }
    }

    @Override
    public String envelopeEncrypt(String plainText, String sm2PublicKeyBase64, byte[] aad) {
        Objects.requireNonNull(plainText, "plainText must not be null");
        byte[] dek = generateSm4Key();
        byte[] iv = new byte[GCM_IV_BYTES];
        secureRandom.nextBytes(iv);
        byte[] cipherWithTag = processGcm(true, dek, iv, aad, plainText.getBytes(StandardCharsets.UTF_8));
        byte[] wrappedDek = sm2EncryptBytes(dek, sm2PublicKeyBase64);
        return ENVELOPE_PREFIX + ":"
                + Base64.getEncoder().encodeToString(wrappedDek) + ":"
                + Base64.getEncoder().encodeToString(iv) + ":"
                + Base64.getEncoder().encodeToString(cipherWithTag);
    }

    @Override
    public String envelopeDecrypt(String envelope, String sm2PrivateKeyBase64, byte[] aad) {
        Objects.requireNonNull(envelope, "envelope must not be null");
        String[] parts = envelope.split(":", -1);
        if (parts.length != 4 || !ENVELOPE_PREFIX.equals(parts[0])) {
            throw new CryptoException("SM4-GCM 信封密文格式非法，期望 env-v1:<wrappedDek>:<iv>:<cipherWithTag>");
        }
        try {
            byte[] wrappedDek = Base64.getDecoder().decode(parts[1]);
            byte[] iv = Base64.getDecoder().decode(parts[2]);
            byte[] cipherWithTag = Base64.getDecoder().decode(parts[3]);
            byte[] dek = sm2DecryptBytes(wrappedDek, sm2PrivateKeyBase64);
            validateSm4Key(dek);
            byte[] plain = processGcm(false, dek, iv, aad, cipherWithTag);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new CryptoException("SM4-GCM 信封密文 Base64 解码失败", e);
        }
    }

    private byte[] sm2EncryptBytes(byte[] plain, String publicKeyBase64) {
        try {
            ECPublicKeyParameters pubKey = parsePublicKey(publicKeyBase64);
            SM2Engine engine = new SM2Engine(SM2Engine.Mode.C1C3C2);
            engine.init(true, new ParametersWithRandom(pubKey, secureRandom));
            return engine.processBlock(plain, 0, plain.length);
        } catch (CryptoException e) {
            throw e;
        } catch (Exception e) {
            throw new CryptoException("SM2 加密失败", e);
        }
    }

    private byte[] sm2DecryptBytes(byte[] cipher, String privateKeyBase64) {
        try {
            ECPrivateKeyParameters privKey = parsePrivateKey(privateKeyBase64);
            SM2Engine engine = new SM2Engine(SM2Engine.Mode.C1C3C2);
            engine.init(false, privKey);
            return engine.processBlock(cipher, 0, cipher.length);
        } catch (CryptoException e) {
            throw e;
        } catch (InvalidCipherTextException e) {
            throw new CryptoException("SM2 解密或密文完整性校验失败", e);
        } catch (Exception e) {
            throw new CryptoException("SM2 解密失败", e);
        }
    }

    private byte[] processGcm(boolean encrypt, byte[] key, byte[] iv, byte[] aad, byte[] input) {
        if (iv == null || iv.length != GCM_IV_BYTES) {
            throw new CryptoException("SM4-GCM IV 长度必须为 12 字节");
        }
        try {
            GCMBlockCipher cipher = GCMBlockCipher.newInstance(new SM4Engine());
            AEADParameters params = new AEADParameters(new KeyParameter(key), GCM_TAG_BITS, iv, aad);
            cipher.init(encrypt, params);
            byte[] output = new byte[cipher.getOutputSize(input.length)];
            int len = cipher.processBytes(input, 0, input.length, output, 0);
            cipher.doFinal(output, len);
            return output;
        } catch (InvalidCipherTextException e) {
            throw new CryptoException("SM4-GCM 认证解密失败：密文、IV 或 AAD 可能已被篡改", e);
        } catch (Exception e) {
            throw new CryptoException("SM4-GCM 处理失败", e);
        }
    }

    private void validateSm4Key(byte[] key) {
        if (key == null || key.length != SM4_KEY_BYTES) {
            throw new CryptoException("SM4 密钥长度必须为 16 字节 (128 bit)");
        }
    }

    private ECPublicKeyParameters parsePublicKey(String publicKeyBase64) {
        try {
            byte[] keyBytes = Base64.getDecoder().decode(publicKeyBase64);
            ECPoint point = SM2_DOMAIN_PARAMS.getCurve().decodePoint(keyBytes);
            return new ECPublicKeyParameters(point, SM2_DOMAIN_PARAMS);
        } catch (Exception e) {
            throw new CryptoException("SM2 公钥解析失败", e);
        }
    }

    private ECPrivateKeyParameters parsePrivateKey(String privateKeyBase64) {
        try {
            byte[] keyBytes = Base64.getDecoder().decode(privateKeyBase64);
            BigInteger d = new BigInteger(1, keyBytes);
            if (d.signum() <= 0 || d.compareTo(SM2_DOMAIN_PARAMS.getN()) >= 0) {
                throw new CryptoException("SM2 私钥标量越界");
            }
            return new ECPrivateKeyParameters(d, SM2_DOMAIN_PARAMS);
        } catch (CryptoException e) {
            throw e;
        } catch (Exception e) {
            throw new CryptoException("SM2 私钥解析失败", e);
        }
    }
}
