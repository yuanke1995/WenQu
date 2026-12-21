package com.wenqu.ai.sandbox;

import com.wenqu.ai.util.Hashes;
import lombok.extern.slf4j.Slf4j;

import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 授权路径上的文件搬运（从 {@link ProvisionerSandboxBackend} 抽出）：快照下载、上传落位、目录列举/创建/删除。
 *
 * <p>这一族全部是「按<b>授权根</b>裁剪过的相对路径」操作，安全边界在两点，且都在调用侧先做：
 * <ul>
 *   <li>路径必须落在授权根内（{@code firstChildRoot} 判过），且<b>不许等于根自身</b>（删除/写入根会被拒）；</li>
 *   <li>命令里的路径一律 base64 编码后由 python 解码——拼进 shell 单引号会被人为构造的路径名击穿。</li>
 * </ul>
 *
 * <p>下载的完整性契约：快照命令先报 size+SHA-256，下载完成后逐字节比对；不一致说明传输期间文件变了，
 * 直接失败并删掉半截产物——宁可让调用方重试，也不留一份「看起来下好了」的错文件。
 */
@Slf4j
final class SandboxAuthorizedFiles {

    private final ProvisionerSandboxBackend backend;

    SandboxAuthorizedFiles(ProvisionerSandboxBackend backend) {
        this.backend = backend;
    }

    /** 授权根下的普通文件是否存在（只认真正拿到的 0；没拿到退出码不等于「这文件在」）。 */
    boolean regularFileExists(String path) {
        String normalized = ProvisionerSandboxBackend.normalizePath(path);
        if (!backend.canReadPathForAuthorized(normalized)){ return false; }
        String root = firstChildRoot(normalized);
        if (root == null){ return false; }
        String pathB64 = b64(normalized);
        String rootB64 = b64(root);
        String command = "python3 -c \"import base64, os, stat; "
                + "path = base64.b64decode('" + pathB64 + "').decode('utf-8'); "
                + "root = base64.b64decode('" + rootB64 + "').decode('utf-8'); "
                + "st = os.lstat(path); "


                                        + "inside = os.path.commonpath([os.path.realpath(path), "
                                        + "os.path.realpath(root)]) == os.path.realpath(root); "
                + "raise SystemExit(0 if stat.S_ISREG(st.st_mode) and inside else 2)\"";
        try {
            ProvisionerSandboxBackend.ExecuteResponse result = backend.execute(command);
            return result.exitCode() != null && result.exitCode() == 0;
        } catch (RuntimeException exc) {
            return false;
        }
    }

    /** 路径所属的授权根（不是根的子路径时返回 null）。 */
    String firstChildRoot(String normalized) {
        for (String candidate : backend.readableRootsForAuthorized()) {
            if (!candidate.equals(normalized) && ProvisionerSandboxBackend.isSameOrChild(normalized, candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /** 下载授权根内的文件到本地路径，返回实际字节数（校验不过会删掉半截产物并抛错）。 */
    int download(String path, String targetPath, int maxBytes) {
        String normalized = ProvisionerSandboxBackend.normalizePath(path);
        String root = firstChildRoot(normalized);
        if (root == null) {
            throw new IllegalArgumentException("file path is outside authorized roots: " + normalized);
        }
        return downloadScoped(normalized, root, targetPath, maxBytes);
    }

    private int downloadScoped(String normalized, String root, String targetPath, int maxBytes) {
        if (maxBytes < 0){ throw new IllegalArgumentException("file download limit must be non-negative"); }
        String[] relativeParts = normalized.substring(root.length() + 1).split("/");
        String exportPath = "/tmp/.yuxi-file-snapshot-" + UUID.randomUUID().toString().replace("-", "");
        String command = SandboxFileScripts.snapshotCommand(root, relativeParts, exportPath, maxBytes);
        RuntimeException operationError = null;
        try {
            String[] meta = snapshotMeta(normalized, exportPath, command);
            int expectedSize = Integer.parseInt(meta[0]);
            String expectedDigest = meta[1];
            return transfer(new TransferSpec(normalized, exportPath, targetPath, maxBytes,
                    expectedSize, expectedDigest));
        } catch (RuntimeException exc) {
            operationError = exc;
            deleteQuietly(targetPath);
            throw exc;
        } finally {
            cleanupSnapshot(exportPath, targetPath, operationError);
        }
    }

    /** 快照命令 → [期望字节数, 期望 SHA-256]（首行缺失时读元数据命令补一次）。 */
    private String[] snapshotMeta(String normalized, String exportPath, String command) {
        ProvisionerSandboxBackend.ExecuteResponse result = backend.execute(command);
        if (result.exitCode() != null && result.exitCode() != 0) {
            SandboxPathRules.raiseAuthorizedPathOperationError(result.output(), normalized,
                    "authorized file snapshot failed: " + normalized);
        }
        String snapshotLine = SandboxFileScripts.firstSnapshotLine(result.output());
        if (snapshotLine == null) {
            ProvisionerSandboxBackend.ExecuteResponse metadata =
                    backend.execute(SandboxFileScripts.metadataCommand(exportPath));
            if (metadata.exitCode() != null && metadata.exitCode() != 0) {
                SandboxPathRules.raiseAuthorizedPathOperationError(
                        metadata.output(), normalized, "sandbox snapshot metadata read failed");
            }
            snapshotLine = SandboxFileScripts.firstSnapshotLine(metadata.output());
            if (snapshotLine == null) {
                throw new RuntimeException("sandbox file snapshot did not report size and checksum");
            }
        }
        String[] tokens = snapshotLine.split(" ");
        return new String[]{tokens[tokens.length - 2], tokens[tokens.length - 1]};
    }

    /** 一次快照下载的路径与完整性期望。 */
    private record TransferSpec(String normalized, String exportPath, String targetPath,
                                int maxBytes, int expectedSize, String expectedDigest) {
    }

    /** 流式取回快照并逐字节校验（大小 + SHA-256）。 */
    private int transfer(TransferSpec spec) {
        SandboxRuntimeClient client = backend.getClient();
        MessageDigest digest = Hashes.newDigest();
        int actualSize = 0;
        try (FileOutputStream out = new FileOutputStream(spec.targetPath())) {
            var dl = client.downloadFile(spec.exportPath(),
                    Duration.ofSeconds(backend.commandTimeoutSecondsForAuthorized()));
            for (byte[] chunk : dl) {
                actualSize += chunk.length;
                if (actualSize > spec.maxBytes()) {
                    throw new FileTransferLimitError("file exceeds transfer limit: " + spec.normalized());
                }
                digest.update(chunk);
                out.write(chunk);
            }
        } catch (java.io.IOException exc) {
            throw new RuntimeException(exc);
        }
        if (actualSize != spec.expectedSize()
                || !Hashes.toHex(digest.digest()).equals(spec.expectedDigest())) {
            throw new IllegalArgumentException("file changed during transfer: " + spec.normalized());
        }
        return actualSize;
    }

    /** 清理快照文件；清理失败且本轮本无错误时，删掉产物并报错（否则只告警）。 */
    private void cleanupSnapshot(String exportPath, String targetPath, RuntimeException operationError) {
        try {
            ProvisionerSandboxBackend.ExecuteResponse cleanup = backend.execute("python3 -c \"import base64,os; "
                    + "p=base64.b64decode('" + b64(exportPath) + "').decode(); os.path.exists(p) and os.unlink(p)\"");
            if (cleanup.exitCode() != null && cleanup.exitCode() != 0 && operationError == null) {
                deleteQuietly(targetPath);
                throw new RuntimeException("sandbox file snapshot cleanup failed: " + exportPath);
            }
        } catch (RuntimeException exc) {
            if (operationError == null) {
                deleteQuietly(targetPath);
                throw exc;
            }
            log.warn("[SANDBOX] 清理文件快照失败 {}: {}", exportPath, exc.toString());
        }
    }

    /** 从本地文件上传到授权根内的路径（先传到 /tmp 再由 python 落位，最后校验退出码）。 */
    void upload(String path, String sourcePath) {
        String normalized = ProvisionerSandboxBackend.normalizePath(path);
        String root = backend.userDataRootForAuthorized();
        if (normalized.equals(root) || !ProvisionerSandboxBackend.isSameOrChild(normalized, root)) {
            throw new IllegalArgumentException("write path is outside authorized roots: " + normalized);
        }
        String[] relativeParts = normalized.substring(root.length() + 1).split("/");
        String exportPath = "/tmp/.yuxi-file-upload-" + UUID.randomUUID().toString().replace("-", "");
        String command = SandboxFileScripts.uploadCommand(root, relativeParts, exportPath);
        SandboxRuntimeClient client = backend.getClient();
        try {
            SandboxRuntimeClient.SandboxWriteResult result = client.uploadFile(
                    new java.io.File(sourcePath), exportPath);
            if (!result.success()) {
                throw new RuntimeException(result.message() != null ? result.message()
                        : "failed to upload source for " + normalized);
            }
        } catch (RuntimeException exc) {
            throw new RuntimeException("failed to read source for " + normalized, exc);
        }
        ProvisionerSandboxBackend.ExecuteResponse install = backend.execute(command);
        if (install.exitCode() != null && install.exitCode() != 0) {
            SandboxPathRules.raiseAuthorizedPathOperationError(install.output(), normalized,
                    "failed to write " + normalized);
        }
    }

    /** 列授权根下的目录（越界拒绝；目录不存在抛 FileNotFoundError）。 */
    List<Map<String, Object>> listDirectory(String path, String root) {
        String normalized = ProvisionerSandboxBackend.normalizePath(path);
        String normalizedRoot = ProvisionerSandboxBackend.normalizePath(root);
        if (!normalized.equals(normalizedRoot)
            && !ProvisionerSandboxBackend.isSameOrChild(normalized, normalizedRoot)) {
            throw new IllegalArgumentException("directory path is outside authorized root: " + normalized);
        }
        String[] relativeParts = relativePartsOf(normalized,
                normalizedRoot);
        ProvisionerSandboxBackend.ExecuteResponse result =
                backend.execute(SandboxFileScripts.listCommand(normalizedRoot, relativeParts));
        if (result.exitCode() != null && result.exitCode() != 0) {
            throw new FileNotFoundError(normalized);
        }
        String payload = SandboxFileScripts.firstSafeListLine(result.output());
        if (payload == null){ throw new RuntimeException("sandbox directory listing did not return a safe payload"); }
        return SandboxFileScripts.parseSafeList(payload);
    }

    /** 在授权根下建一层目录，返回新目录绝对路径（名字必须是单段，防 ../ 穿越）。 */
    String createDirectory(String parentPath, String name, String root) {
        if (name == null || name.isEmpty() || name.equals(".") || name.equals("..")
                || name.contains("/") || name.contains("\\")) {
            throw new IllegalArgumentException("directory name must be one path component");
        }
        String normalizedParent = ProvisionerSandboxBackend.normalizePath(parentPath);
        String normalizedRoot = ProvisionerSandboxBackend.normalizePath(root);
        if (!normalizedParent.equals(normalizedRoot)
                && !ProvisionerSandboxBackend.isSameOrChild(normalizedParent, normalizedRoot)) {
            throw new IllegalArgumentException("parent path is outside authorized root");
        }
        String targetPath = normalizedParent.replaceAll("/+$", "") + "/" + name;
        String[] relativeParts = relativePartsOf(normalizedParent, normalizedRoot);
        ProvisionerSandboxBackend.ExecuteResponse result =
                backend.execute(SandboxFileScripts.mkdirCommand(normalizedRoot, relativeParts, name));
        if (result.exitCode() != null && result.exitCode() != 0) {
            throw new IllegalArgumentException(result.output() == null || result.output().isEmpty()
                    ? "failed to create directory" : result.output());
        }
        return targetPath;
    }

    /** 删除授权根下的路径（不许删根自身）。 */
    void delete(String path, String root) {
        String normalized = ProvisionerSandboxBackend.normalizePath(path);
        String normalizedRoot = ProvisionerSandboxBackend.normalizePath(root);
        if (normalized.equals(normalizedRoot) || !ProvisionerSandboxBackend.isSameOrChild(normalized, normalizedRoot)) {
            throw new IllegalArgumentException("delete path is outside authorized root or is the root");
        }
        String[] parts = normalized.substring(normalizedRoot.length() + 1).split("/");
        ProvisionerSandboxBackend.ExecuteResponse result =
                backend.execute(SandboxFileScripts.deleteCommand(normalizedRoot, parts));
        if (result.exitCode() != null && result.exitCode() != 0){ throw new FileNotFoundError(normalized); }
    }

    /** 相对授权根的子路径段（等于根时为空数组）。 */
    private static String[] relativePartsOf(String normalized, String normalizedRoot) {
        return normalized.equals(normalizedRoot)
                ? new String[0]
                : normalized.substring(normalizedRoot.length() + 1).split("/");
    }

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static void deleteQuietly(String targetPath) {
        try {
            java.nio.file.Files.deleteIfExists(java.nio.file.Path.of(targetPath));
        } catch (Exception ignore) {
            // best-effort
        }
    }
}
