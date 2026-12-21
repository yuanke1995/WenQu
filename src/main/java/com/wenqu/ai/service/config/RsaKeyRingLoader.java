package com.wenqu.ai.service.config;

import lombok.extern.slf4j.Slf4j;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;

import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * RSA 密钥环目录加载：读取 v{n}.key、必要时生成 v1、目录内有解析不了的密钥文件时禁止自动生成。
 */
@Slf4j
final class RsaKeyRingLoader {

    private static final Pattern KEY_FILE = Pattern.compile("^v(\\d+)\\.key$");

    private final Path dir;

    /** 目录里有解析不了的密钥文件时置真：禁止自动生成新密钥覆盖它们（覆盖＝存量密文永久失效） */
    private boolean unreadableKeyPresent;

    RsaKeyRingLoader(Path dir) {
        this.dir = dir;
    }

    List<DeploymentSecrets.RsaKey> load() {
        unreadableKeyPresent = false;
        List<DeploymentSecrets.RsaKey> ring = readRingDir();
        if (ring.isEmpty() && unreadableKeyPresent) {
            log.error("[Secrets] 密钥目录 {} 里有解析不了的密钥文件，不会自动生成新密钥——"
                    + "覆盖它等于让存量密文永久失效。请人工修复该文件（或从备份放回）后重启", dir);
            return List.of();
        }
        if (ring.isEmpty()) {
            generateInto(1);
            ring = readRingDir();
        }
        ring.sort(Comparator.comparingInt(DeploymentSecrets.RsaKey::version).reversed());
        return List.copyOf(ring);
    }

    private List<DeploymentSecrets.RsaKey> readRingDir() {
        List<DeploymentSecrets.RsaKey> found = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return found;
        }
        try (var stream = Files.list(dir)) {
            for (Path p : stream.sorted().toList()) {
                Matcher m = KEY_FILE.matcher(p.getFileName().toString());
                if (!m.matches()) {
                    continue;
                }
                int version = Integer.parseInt(m.group(1));
                try {
                    DeploymentSecrets.RsaKey key = RsaKeyPemCodec.read(p, version);
                    if (key != null) {
                        found.add(key);
                    }
                } catch (Exception e) {
                    unreadableKeyPresent = true;
                    log.error("[Secrets] 密钥文件 {} 无法解析，已跳过（该 kid 的存量密文将无法解密）: {}",
                            p, e.getMessage());
                }
            }
        } catch (Exception e) {
            log.error("[Secrets] 读取密钥环目录 {} 失败: {}", dir, e.getMessage());
        }
        return found;
    }

    private void generateInto(int version) {
        Path target = dir.resolve("v" + version + ".key");
        if (Files.exists(target)) {
            log.error("[Secrets] {} 已存在但不合法，且不覆盖——请人工检查该文件", target);
            return;
        }
        try {
            DeploymentSecrets.RsaKey key = RsaKeyPemCodec.generate(version);
            Files.createDirectories(dir);
            writePem(target, key);
            log.warn("[Secrets] 密钥目录内没有 RSA 密钥，已生成 v{} 写入 {}——多副本必须挂载同一密钥目录，"
                    + "否则各副本密钥不同，A 副本加密的凭据在 B 副本无法解密", version, dir);
        } catch (Exception e) {
            log.error("[Secrets] RSA 密钥生成失败，敏感配置将以明文存储: {}", e.getMessage());
        }
    }

    /** 标准 PKCS#8 PEM 私钥（openssl / keytool / Vault 导出的形态都能被 PEMParser 读回） */
    private void writePem(Path file, DeploymentSecrets.RsaKey key) throws Exception {
        StringWriter out = new StringWriter();
        try (JcaPEMWriter writer = new JcaPEMWriter(out)) {
            writer.writeObject(key.privateKey());
            writer.flush();
        }
        Files.writeString(file, out.toString(), StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (Exception ignored) {
            // 非 POSIX 文件系统设不了权限，不影响功能
        }
    }
}
