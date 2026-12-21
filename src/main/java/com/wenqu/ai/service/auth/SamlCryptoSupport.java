package com.wenqu.ai.service.auth;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/**
 * SAML 证书 / 私钥 / 配置指纹工具（从 {@link SamlService} 抽出）。
 */
final class SamlCryptoSupport {

    private SamlCryptoSupport() {
    }

    /** PEM 正文 → X509Certificate（手填 IdP/SP 证书用；失败抛 IllegalArgumentException） */
    static X509Certificate parseCertificate(String pem) {
        try {
            String body = pem == null ? "" : pem
                    .replace("-----BEGIN CERTIFICATE-----", "")
                    .replace("-----END CERTIFICATE-----", "")
                    .replaceAll("\\s", "");
            byte[] der = Base64.getDecoder().decode(body);
            return (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(der));
        } catch (Exception e) {
            throw new IllegalArgumentException("X.509 证书解析失败: " + e.getMessage(), e);
        }
    }

    /** PEM PKCS#8 私钥 → RSAPrivateKey（SP 签名用；失败抛 IllegalArgumentException） */
    static RSAPrivateKey parsePrivateKey(String pem) {
        try {
            String body = pem == null ? "" : pem
                    .replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .replace("-----BEGIN RSA PRIVATE KEY-----", "")
                    .replace("-----END RSA PRIVATE KEY-----", "")
                    .replaceAll("\\s", "");
            byte[] der = Base64.getDecoder().decode(body);
            var spec = new PKCS8EncodedKeySpec(der);
            var key = KeyFactory.getInstance("RSA").generatePrivate(spec);
            return (RSAPrivateKey) key;
        } catch (Exception e) {
            throw new IllegalArgumentException("SP 私钥解析失败（须为 PKCS#8 RSA 私钥）: " + e.getMessage(), e);
        }
    }

    /** config 短指纹（日志/异常定位用，不回显内容） */
    static String briefFingerprint(JsonNode c) {
        if (c == null){ return "null"; }
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(c.toString().getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(d).substring(0, 8);
        } catch (Exception e) {
            return "err";
        }
    }
}
