package com.wenqu.ai.sandbox;

import io.agentscope.harness.agent.filesystem.model.FileDownloadResponse;
import io.agentscope.harness.agent.filesystem.model.FileUploadResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 沙箱文件字节搬运：上传落临时文件后交给 client、下载分块拼装并限上限。
 */
@Slf4j
@RequiredArgsConstructor
final class SandboxFileTransfer {

    /** 下载超时的兜底（问渠 client 的默认行为是可不给，由沙盒侧超时决定）。 */
    private static final Duration DOWNLOAD_TIMEOUT = Duration.ofSeconds(120);
    /** 上传用的临时目录；进程退出即清理，不落沙盒工作区。 */
    private static final String UPLOAD_TMP_DIR = System.getProperty("java.io.tmpdir");
    /** 单文件下载上限；与后端二进制预览上限同量级，避免框架工具为大文件吃满堆。 */
    private static final int MAX_DOWNLOAD_BYTES = 64 * 1024 * 1024;

    private final ProvisionerSandboxBackend backend;

    List<FileUploadResponse> upload(List<Map.Entry<String, byte[]>> files) {
        List<FileUploadResponse> results = new ArrayList<>();
        if (files == null || files.isEmpty()) {
            return results;
        }
        for (Map.Entry<String, byte[]> entry : files) {
            String path = entry.getKey();
            byte[] content = entry.getValue();
            String target = backend.workspaceAbsolutePath(path);
            String denied = backend.guardWrite(target);
            if (denied != null) {
                results.add(FileUploadResponse.fail(path, denied));
                continue;
            }
            File tmp = null;
            try {
                tmp = File.createTempFile("wq-upload-", ".bin", new File(UPLOAD_TMP_DIR));
                Files.write(tmp.toPath(), content == null ? new byte[0] : content);
                SandboxRuntimeClient.SandboxWriteResult r =
                        backend.getClient().uploadFile(tmp, target);
                results.add(r.success()
                        ? FileUploadResponse.success(path)
                        : FileUploadResponse.fail(path, r.message()));
            } catch (IOException | RuntimeException e) {
                log.warn("[SANDBOX] 上传失败 path={}: {}", path, e.toString());
                results.add(FileUploadResponse.fail(path, "上传失败：" + e.getMessage()));
            } finally {
                if (tmp != null && tmp.exists() && !tmp.delete()) {
                    tmp.deleteOnExit();
                }
            }
        }
        return results;
    }

    List<FileDownloadResponse> download(List<String> paths) {
        List<FileDownloadResponse> results = new ArrayList<>();
        if (paths == null || paths.isEmpty()) {
            return results;
        }
        for (String path : paths) {
            try {
                String target = backend.workspaceAbsolutePath(path);
                String denied = backend.guardRead(target);
                if (denied != null) {
                    results.add(FileDownloadResponse.fail(path, denied));
                    continue;
                }
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                for (byte[] chunk : backend.getClient().downloadFile(
                        backend.workspaceAbsolutePath(path), DOWNLOAD_TIMEOUT)) {
                    if (chunk == null || chunk.length == 0){ continue; }
                    if (buf.size() + chunk.length > MAX_DOWNLOAD_BYTES) {
                        results.add(FileDownloadResponse.fail(path,
                                "文件超过可下载上限（" + MAX_DOWNLOAD_BYTES + " 字节），请改用分段读取或命令处理"));
                        buf = null;
                        break;
                    }
                    buf.write(chunk);
                }
                if (buf != null) {
                    results.add(FileDownloadResponse.success(path, buf.toByteArray()));
                }
            } catch (IOException | RuntimeException e) {
                log.warn("[SANDBOX] 下载失败 path={}: {}", path, e.toString());
                results.add(FileDownloadResponse.fail(path, "下载失败：" + e.getMessage()));
            }
        }
        return results;
    }
}
