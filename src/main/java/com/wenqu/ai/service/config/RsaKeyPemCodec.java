package com.wenqu.ai.service.config;

import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;

/**
 * RSA 密钥 PEM 编解码与生成（PKCS#1 / PKCS#8 / OpenSSL 3 v2 均经 BouncyCastle 解析）。
 */
final class RsaKeyPemCodec {

    private static final int KEY_SIZE = 2048;

    private RsaKeyPemCodec() {
    }

    /** PEM 私钥 → RSA 密钥对（公钥从私钥模数导出，不落第二份文件） */
    static DeploymentSecrets.RsaKey read(Path file, int version) throws Exception {
        try (PEMParser parser = new PEMParser(new StringReader(Files.readString(file, StandardCharsets.UTF_8)))) {
            Object object = parser.readObject();
            JcaPEMKeyConverter converter = new JcaPEMKeyConverter();
            PrivateKey privateKey;
            if (object instanceof PEMKeyPair pair) {
                privateKey = converter.getKeyPair(pair).getPrivate();
            } else if (object instanceof PrivateKeyInfo info) {
                privateKey = converter.getPrivateKey(info);
            } else {
                throw new IllegalStateException("文件里没有私钥对象（读到 " + object + "）");
            }
            return toRsaKey(version, privateKey);
        }
    }

    static DeploymentSecrets.RsaKey generate(int version) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(KEY_SIZE);
        KeyPair pair = generator.generateKeyPair();
        return new DeploymentSecrets.RsaKey(version, (RSAPrivateKey) pair.getPrivate(),
                (RSAPublicKey) pair.getPublic());
    }

    private static DeploymentSecrets.RsaKey toRsaKey(int version, PrivateKey privateKey) throws Exception {
        if (!(privateKey instanceof RSAPrivateKey rsaPrivate)) {
            throw new IllegalStateException("不是 RSA 私钥（" + privateKey.getAlgorithm() + "）");
        }
        // 公钥从私钥自带的模数+公钥指数导出（CRT 形态才有 publicExponent），省得再存一份公钥文件
        if (!(rsaPrivate instanceof RSAPrivateCrtKey crt)) {
            throw new IllegalStateException("不是 RSA CRT 私钥（无法导出公钥，JWE 加密需要公钥）");
        }
        PublicKey publicKey = KeyFactory.getInstance("RSA").generatePublic(
                new RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent()));
        return new DeploymentSecrets.RsaKey(version, rsaPrivate, (RSAPublicKey) publicKey);
    }
}
