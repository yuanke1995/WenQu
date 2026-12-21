package com.wenqu.ai.sandbox;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;

/**
 * 沙盒文件读取（从 {@link ProvisionerSandboxBackend#read} 抽出）：文本行窗口、图片 base64、文档/二进制拒绝。
 *
 * <p>三条口径：
 * <ul>
 *   <li><b>类型先行</b>：按扩展名把「图片 / 文档 / 二进制」分出来再读——文档类直接回「请先用 OCR 转
 *       Markdown」，二进制回「不支持」，都不把乱码塞给模型；</li>
 *   <li><b>行窗口</b>：文本按 offset+limit 取窗口，行号从 1 起；limit≤0 = 明确要求 0 行；</li>
 *   <li><b>图片走 base64</b>：先查大小再读，超过预览上限直接回错误串（不读半截图）。</li>
 * </ul>
 */
final class SandboxFileReader {

    private static final int MAX_BINARY_BYTES = 1_000_000;

    private static final String BINARY_PREVIEW_TOO_LARGE_ERROR =
            "Binary file exceeds maximum preview size of " + MAX_BINARY_BYTES + " bytes";
    private static final String DOCUMENT_READ_ERROR =
            "read_file does not support PDF or Office documents. Use ocr_parse_file to convert the"
                    + " file to Markdown first.";
    private static final String BINARY_READ_ERROR =
            "read_file only supports UTF-8 text and image files. This file type is not supported.";

    private final ProvisionerSandboxBackend backend;

    SandboxFileReader(ProvisionerSandboxBackend backend) {
        this.backend = backend;
    }

    ProvisionerSandboxBackend.ReadResult read(String filePath) {
        return read(filePath, 0, 2000);
    }

    ProvisionerSandboxBackend.ReadResult read(String filePath, int offset, Integer limit) {
        String normalized;
        try {
            normalized = ProvisionerSandboxBackend.normalizePath(filePath);
        } catch (RuntimeException exc) {
            return ProvisionerSandboxBackend.ReadResult.errorOf(
                    "Invalid path '" + filePath + "': " + exc.getMessage());
        }
        if (!backend.canReadPathForAuthorized(normalized)) {
            return ProvisionerSandboxBackend.ReadResult.errorOf(SandboxPathRules.permissionError("read", normalized));
        }
        if (limit != null && limit <= 0){ return ProvisionerSandboxBackend.ReadResult.noLinesRequested(); }
        int startLine = Math.max(0, offset) + 1;
        try {
            return readTyped(normalized, filePath, startLine, limit);
        } catch (RuntimeException exc) {
            String error = SandboxPathRules.describeReadError(filePath, exc);
            return ProvisionerSandboxBackend.ReadResult.errorOf(SandboxPathRules.stripErrorPrefix(error));
        }
    }

    /** 按扩展名分派：图片 → base64；文档/二进制 → 明确错误；其余 → 文本窗口。 */
    private ProvisionerSandboxBackend.ReadResult readTyped(String normalized, String filePath,
                                                           int startLine, Integer limit) {
        String kind = SandboxPathRules.readFileKind(normalized);
        if ("image".equals(kind)){ return readBase64File(normalized); }
        if ("document".equals(kind)) {
            fileSizeBytes(normalized);
            return ProvisionerSandboxBackend.ReadResult.errorOf(DOCUMENT_READ_ERROR);
        }
        if ("binary".equals(kind)) {
            fileSizeBytes(normalized);
            return ProvisionerSandboxBackend.ReadResult.errorOf(BINARY_READ_ERROR);
        }
        byte[] content;
        try {
            content = readBinary(normalized, startLine - 1, limit);
        } catch (RuntimeException exc) {
            if (!SandboxPathRules.isUtf8DecodeFailure(exc)){ throw exc; }
            return ProvisionerSandboxBackend.ReadResult.errorOf(BINARY_READ_ERROR);
        }
        return textContentReadResult(content, startLine);
    }

    private byte[] readBinary(String path, int offset, Integer limit) {
        int[] window = SandboxPathRules.readWindow(offset, limit);
        SandboxRuntimeClient client = backend.getClient();
        SandboxRuntimeClient.SandboxReadFileResult result = client.readFile(
                path, window[0], limit == null ? null : window[1]);
        return normalizeReadContent(result);
    }

    private static byte[] normalizeReadContent(SandboxRuntimeClient.SandboxReadFileResult result) {
        if (result.content() == null){ return new byte[0]; }
        if ("base64".equalsIgnoreCase(result.encoding())){ return Base64.getDecoder().decode(result.content()); }
        return result.content();
    }

    /** 图片预览：先查大小（超限直接报错，不读半截图），再以 base64 回传。 */
    private ProvisionerSandboxBackend.ReadResult readBase64File(String path) {
        if (fileSizeBytes(path) > MAX_BINARY_BYTES) {
            return ProvisionerSandboxBackend.ReadResult.errorOf(BINARY_PREVIEW_TOO_LARGE_ERROR);
        }
        return new ProvisionerSandboxBackend.ReadResult(null, false,
                new ProvisionerSandboxBackend.FileData(readFileBase64(path), "base64"), 0, 0, 0, null);
    }

    private int fileSizeBytes(String path) {
        String pathB64 = b64(path);
        String command = "python3 -c \"import base64, os, stat; "
                + "path = base64.b64decode('" + pathB64 + "').decode('utf-8'); "
                + "st = os.stat(path); "
                + "print(st.st_size if stat.S_ISREG(st.st_mode) else -1)\"";
        ProvisionerSandboxBackend.ExecuteResponse result = backend.execute(command);
        if (result.exitCode() != null && result.exitCode() != 0) {
            String detail = result.output() == null ? "" : result.output().strip();
            throw new RuntimeException(detail.isEmpty() ? "failed to stat '" + path + "'" : detail);
        }
        String output = result.output() == null ? "" : result.output().strip();
        String[] lines = output.split("\n");
        String last = lines.length == 0 ? "" : lines[lines.length - 1].strip();
        int size;
        try {
            size = Integer.parseInt(last);
        } catch (NumberFormatException exc) {
            throw new RuntimeException("failed to stat '" + path + "'");
        }
        if (size < 0){ throw new IsADirectoryError(path); }
        return size;
    }

    /** 读文件并 base64（沙盒内编码后回传，避免二进制经文本通道损坏）。 */
    private String readFileBase64(String path) {
        String pathB64 = b64(path);
        String outputPath = "/tmp/yuxi-read-file-" + UUID.randomUUID().toString().replace("-", "") + ".b64";
        String outputPathB64 = b64(outputPath);
        String command = "python3 -c \"import base64; "
                + "path = base64.b64decode('" + pathB64 + "').decode('utf-8'); "
                + "output_path = base64.b64decode('" + outputPathB64 + "').decode('utf-8'); "
                + "open(output_path, 'w').write(base64.b64encode(open(path, 'rb').read()).decode('ascii'))\"";
        SandboxRuntimeClient client = backend.getClient();
        try {
            ProvisionerSandboxBackend.ExecuteResponse result = backend.execute(command);
            String output = result.output() == null ? "" : result.output();
            if (result.exitCode() != null && result.exitCode() != 0) {
                throw new RuntimeException(output.strip().isEmpty()
                        ? "failed to read '" + path + "'" : output.strip());
            }
            String content = new String(readBinary(outputPath, 0, null), StandardCharsets.US_ASCII).strip();
            Base64.getDecoder().decode(content);   // 形状校验：坏 base64 当场炸，不把脏串交给上层
            return content;
        } finally {
            try {
                client.execCommand("rm -f " + outputPath, Duration.ofSeconds(10), false);
            } catch (RuntimeException ignore) {
                // best-effort cleanup
            }
        }
    }

    private static ProvisionerSandboxBackend.ReadResult textContentReadResult(byte[] content, int startLine) {
        if (SandboxPathRules.looksLikeBinary(content)) {
            return ProvisionerSandboxBackend.ReadResult.errorOf(BINARY_READ_ERROR);
        }
        return textReadResult(new String(content, StandardCharsets.UTF_8), startLine);
    }

    private static ProvisionerSandboxBackend.ReadResult textReadResult(String text, int startLine) {
        String[] lines = text.split("\n", -1);
        int linesReturned = lines.length;
        if (linesReturned <= 0) {
            return new ProvisionerSandboxBackend.ReadResult(null, false,
                    new ProvisionerSandboxBackend.FileData(text, "utf-8"), startLine, 0, 0, null);
        }
        int endLine = startLine + linesReturned - 1;
        return new ProvisionerSandboxBackend.ReadResult(null, false,
                new ProvisionerSandboxBackend.FileData(text, "utf-8"), startLine, endLine, endLine, null);
    }

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }
}
