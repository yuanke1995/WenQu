package com.wenqu.ai.sandbox;

import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * 沙盒列目录与文件上传/下载（从 {@link ProvisionerSandboxBackend} 抽出）。
 */
final class ProvisionerSandboxFileTransfer {

    private ProvisionerSandboxFileTransfer() {
    }

    static ProvisionerSandboxBackend.LsResult ls(ProvisionerSandboxBackend backend, String dir) {
        String normalized;
        try {
            normalized = ProvisionerSandboxBackend.normalizePath(dir);
        } catch (RuntimeException exc) {
            return new ProvisionerSandboxBackend.LsResult("Invalid path '" + dir + "': " + exc.getMessage(), null);
        }
        if (!backend.canListPath(normalized)) {
            return new ProvisionerSandboxBackend.LsResult(
                    SandboxPathRules.permissionError("read", normalized), null);
        }
        return listNormalized(backend, dir, normalized);
    }

    private static ProvisionerSandboxBackend.LsResult listNormalized(
            ProvisionerSandboxBackend backend, String dir, String normalized) {
        try {
            SandboxRuntimeClient client = backend.getClient();
            SandboxRuntimeClient.SandboxListPathResult result = client.listPath(normalized, false, true);
            List<SandboxRuntimeClient.SandboxFileEntry> entries =
                    result.files() == null ? List.of() : result.files();
            List<ProvisionerSandboxBackend.FsEntry> infos = new ArrayList<>();
            for (SandboxRuntimeClient.SandboxFileEntry entry : entries) {
                infos.add(new ProvisionerSandboxBackend.FsEntry(entry.path(), entry.isDirectory(), entry.size()));
            }
            return new ProvisionerSandboxBackend.LsResult(null,
                    SandboxPathRules.filterReadableInfos(infos, backend::canListPath));
        } catch (RuntimeException exc) {
            String message = exc.getMessage() == null ? "Failed to list '" + dir + "'" : exc.getMessage();
            return new ProvisionerSandboxBackend.LsResult(message, null);
        }
    }

    static List<ProvisionerSandboxBackend.FileUploadResponse> uploadFiles(
            ProvisionerSandboxBackend backend, List<Map.Entry<String, byte[]>> files) {
        List<ProvisionerSandboxBackend.FileUploadResponse> responses = new ArrayList<>();
        for (Map.Entry<String, byte[]> entry : files) {
            responses.add(uploadOne(backend, entry.getKey(), entry.getValue()));
        }
        return responses;
    }

    private static ProvisionerSandboxBackend.FileUploadResponse uploadOne(
            ProvisionerSandboxBackend backend, String path, byte[] content) {
        try {
            String normalized = ProvisionerSandboxBackend.normalizePath(path);
            if (!backend.canWritePath(normalized)) {
                return new ProvisionerSandboxBackend.FileUploadResponse(normalized, "permission_denied");
            }
            ProvisionerSandboxFileEditor.ensureParentDirectory(backend, normalized);
            SandboxRuntimeClient client = backend.getClient();
            SandboxRuntimeClient.SandboxWriteResult result = client.writeFile(
                    normalized, Base64.getEncoder().encodeToString(content), "base64");
            if (!result.success()) {
                throw new RuntimeException(result.message() != null ? result.message() : "Upload failed");
            }
            return new ProvisionerSandboxBackend.FileUploadResponse(normalized, null);
        } catch (PermissionError exc) {
            return new ProvisionerSandboxBackend.FileUploadResponse(path, "permission_denied");
        } catch (IsADirectoryError exc) {
            return new ProvisionerSandboxBackend.FileUploadResponse(path, "is_directory");
        } catch (FileNotFoundError exc) {
            return new ProvisionerSandboxBackend.FileUploadResponse(path, "file_not_found");
        } catch (RuntimeException exc) {
            return new ProvisionerSandboxBackend.FileUploadResponse(path, "invalid_path");
        }
    }

    static List<ProvisionerSandboxBackend.DownloadResult> downloadFiles(
            ProvisionerSandboxBackend backend, List<String> paths) {
        List<ProvisionerSandboxBackend.DownloadResult> responses = new ArrayList<>();
        for (String path : paths) {
            responses.add(downloadOne(backend, path));
        }
        return responses;
    }

    private static ProvisionerSandboxBackend.DownloadResult downloadOne(
            ProvisionerSandboxBackend backend, String path) {
        try {
            String normalized = ProvisionerSandboxBackend.normalizePath(path);
            if (!backend.canReadPath(normalized)) {
                return new ProvisionerSandboxBackend.DownloadResult("permission_denied", null);
            }
            SandboxRuntimeClient client = backend.getClient();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            for (byte[] chunk : client.downloadFile(normalized,
                    Duration.ofSeconds(backend.commandTimeoutSeconds()))) {
                buf.writeBytes(chunk);
            }
            return new ProvisionerSandboxBackend.DownloadResult(null, buf.toByteArray());
        } catch (IllegalArgumentException exc) {
            return new ProvisionerSandboxBackend.DownloadResult("invalid_path", null);
        } catch (RuntimeException exc) {
            return downloadFailure(exc);
        }
    }

    private static ProvisionerSandboxBackend.DownloadResult downloadFailure(RuntimeException exc) {
        if (SandboxPathRules.isMissingFileError(exc)) {
            return new ProvisionerSandboxBackend.DownloadResult("file_not_found", null);
        }
        return new ProvisionerSandboxBackend.DownloadResult("read_failed: " + exc, null);
    }
}
