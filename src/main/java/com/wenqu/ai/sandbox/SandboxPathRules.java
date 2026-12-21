package com.wenqu.ai.sandbox;

import java.nio.ByteBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/**
 * 沙盒路径/文件分类/错误映射的纯规则（从 {@link ProvisionerSandboxBackend} 抽出）。
 *
 * <p>这些函数只做输入到输出的判定，不碰会话状态；读写授权的唯一入口仍留在 backend 的
 * {@code guardRead/guardList/guardWrite}，避免「一份权限两处实现」。
 */
final class SandboxPathRules {

    private SandboxPathRules() {}

    private static final Set<String> IMAGE_EXTENSIONS = Set.of(
            ".gif", ".heic", ".heif", ".jpeg", ".jpg", ".png", ".webp");
    private static final Set<String> DOCUMENT_EXTENSIONS = Set.of(
            ".doc", ".docx", ".pdf", ".ppt", ".pptx", ".xls", ".xlsx");
    private static final Set<String> BINARY_BY_EXTENSION = Set.of(
            ".mp3", ".mp4", ".wav", ".mov", ".avi", ".mkv", ".webm",
            ".zip", ".gz", ".tar", ".tgz", ".7z", ".rar", ".bz2", ".xz",
            ".bin", ".exe", ".dll", ".so", ".dylib", ".class", ".o", ".pyc");

    static String permissionError(String operation, String path) {
        return "permission denied for " + operation + " on '" + path + "'";
    }

    /** 把「搜索根」从 glob 里剥出来（对应 _glob_for_search_root）。 */
    static String globForSearchRoot(String pattern, String root) {
        String bare = (pattern == null ? "*" : pattern).replaceAll("^/+", "");
        String bareRoot = root.replaceAll("^/+", "").replaceAll("/+$", "");
        if (bare.equals(bareRoot)) {
            return "*";
        }
        String prefix = bareRoot + "/";
        if (bare.startsWith(prefix)) {
            String rest = bare.substring(prefix.length());
            return rest.isEmpty() ? "*" : rest;
        }
        return pattern;
    }

    private static String suffix(String path) {
        int dot = path.lastIndexOf('.');
        if (dot < 0) {
            return "";
        }
        return path.substring(dot).toLowerCase();
    }

    static String readFileKind(String path) {
        String ext = suffix(path);
        if (IMAGE_EXTENSIONS.contains(ext)) {
            return "image";
        }
        if (DOCUMENT_EXTENSIONS.contains(ext)) {
            return "document";
        }
        if (!"text".equals(getFileType(path))) {
            return "binary";
        }
        return "text";
    }

    /** 扩展名启发式文件类型（对应 deepagents _get_file_type；能力差异见 backend 类注释）。 */
    static String getFileType(String path) {
        String ext = suffix(path);
        if (BINARY_BY_EXTENSION.contains(ext)) {
            return "binary";
        }
        return "text";
    }

    static int[] readWindow(int offset, Integer limit) {
        int startLine = Math.max(0, offset);
        Integer endLine = limit == null ? null : startLine + limit;
        return new int[] {startLine, endLine == null ? Integer.MAX_VALUE : endLine};
    }

    static boolean looksLikeBinary(byte[] content) {
        if (content == null || content.length == 0) {
            return false;
        }
        for (byte b : content) {
            if (b == 0) {
                return true;
            }
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            decoder.decode(ByteBuffer.wrap(content));
            return false;
        } catch (Exception exc) {
            return true;
        }
    }

    static boolean isUtf8DecodeFailure(RuntimeException exc) {
        String detail = exc.getMessage() == null ? "" : exc.getMessage().toLowerCase();
        return detail.contains("utf-8") && (detail.contains("decode") || detail.contains("malformed"));
    }

    static boolean isMissingFileError(RuntimeException exc) {
        if (exc instanceof FileNotFoundError) {
            return true;
        }
        String detail = exc.getMessage() == null ? "" : exc.getMessage().toLowerCase();
        return detail.contains("status_code: 404") || detail.contains("file does not exist");
    }

    /** 把远程脚本输出里的错误信号映射成本工程的异常类型。 */
    static void raiseAuthorizedPathOperationError(String output, String path, String fallback) {
        String detail = output == null ? "" : output;
        if (detail.contains("FileNotFoundError") || detail.contains("No such file or directory")) {
            throw new FileNotFoundError(path);
        }
        if (detail.contains("IsADirectoryError") || detail.contains("source is a directory")) {
            throw new IsADirectoryError(path);
        }
        if (detail.contains("OverflowError") || detail.contains("exceeds transfer limit")) {
            throw new FileTransferLimitError("file exceeds transfer limit");
        }
        if (detail.contains("NotADirectoryError")
                || detail.contains("PermissionError")
                || detail.contains("Too many levels of symbolic links")
                || detail.contains("source is not regular")) {
            throw new PermissionError(path);
        }
        throw new RuntimeException(detail.isEmpty() ? fallback : detail);
    }

    static String describeReadError(String filePath, RuntimeException exc) {
        if (exc instanceof FileNotFoundError) {
            return "Error: File '" + filePath + "' not found";
        }
        if (exc instanceof IsADirectoryError) {
            return "Error: Path '" + filePath + "' is a directory";
        }
        if (exc instanceof PermissionError) {
            return "Error: Access denied for '" + filePath + "'";
        }
        if (exc instanceof IllegalArgumentException) {
            return "Error: Invalid path '" + filePath + "': " + exc.getMessage();
        }
        String detail = exc.getMessage() == null ? "" : exc.getMessage().strip();
        if (!detail.isEmpty()) {
            return "Error: Failed to read '" + filePath + "': " + detail;
        }
        return "Error: Failed to read '" + filePath + "'";
    }

    static String stripErrorPrefix(String error) {
        if (error.startsWith("Error: ")) {
            return error.substring("Error: ".length());
        }
        return error;
    }

    static boolean containsTraversal(String pattern) {
        for (String part : pattern.split("/")) {
            if ("..".equals(part)) {
                return true;
            }
        }
        return false;
    }

    static List<SandboxFsBackend.FsEntry> filterReadableInfos(List<SandboxFsBackend.FsEntry> infos,
        java.util.function.Predicate<String> canList) {
        List<SandboxFsBackend.FsEntry> result = new java.util.ArrayList<>();
        for (SandboxFsBackend.FsEntry info : infos) {
            String path;
            try {
                path = ProvisionerSandboxBackend.normalizePath(info.path);
            } catch (RuntimeException exc) {
                continue;
            }
            if (canList.test(path)) {
                result.add(info);
            }
        }
        return result;
    }

    static List<ProvisionerSandboxBackend.GrepMatch> filterReadableMatches(List<ProvisionerSandboxBackend.GrepMatch> matches,
                                                  java.util.function.Predicate<String> canRead) {
        List<ProvisionerSandboxBackend.GrepMatch> result = new java.util.ArrayList<>();
        for (ProvisionerSandboxBackend.GrepMatch match : matches) {
            String path;
            try {
                path = ProvisionerSandboxBackend.normalizePath(match.path);
            } catch (RuntimeException exc) {
                continue;
            }
            if (canRead.test(path)) {
                result.add(match);
            }
        }
        return result;
    }
}
