package com.wenqu.ai.sandbox;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 沙盒内写 / 编辑 / 内部落盘（从 {@link ProvisionerSandboxBackend} 抽出）。
 */
final class ProvisionerSandboxFileEditor {

    private ProvisionerSandboxFileEditor() {
    }

    static ProvisionerSandboxBackend.EditResult edit(ProvisionerSandboxBackend backend, String filePath,
                                                     String oldString, String newString, boolean replaceAll) {
        String normalized;
        try {
            normalized = ProvisionerSandboxBackend.normalizePath(filePath);
        } catch (RuntimeException exc) {
            return new ProvisionerSandboxBackend.EditResult(
                    "Error: Invalid path '" + filePath + "': " + exc.getMessage(), null, null);
        }
        if (!backend.canWritePath(normalized)) {
            return new ProvisionerSandboxBackend.EditResult(
                    "Error: " + SandboxPathRules.permissionError("write", normalized), null, null);
        }
        String text;
        try {
            text = new String(readBinary(backend, normalized, 0, null), StandardCharsets.UTF_8);
        } catch (RuntimeException ignore) {
            return new ProvisionerSandboxBackend.EditResult("Error: File '" + filePath + "' not found", null, null);
        }
        int count = countOccurrences(text, oldString);
        String countError = occurrenceError(count, oldString, replaceAll);
        if (countError != null) {
            return new ProvisionerSandboxBackend.EditResult(countError, null, null);
        }
        return applyReplacement(backend,
                new Replacement(normalized, filePath, oldString, newString, replaceAll, count));
    }

    /** 替换落位所需的路径与替换参数。 */
    private record Replacement(String normalized, String filePath, String oldString,
                               String newString, boolean replaceAll, int count) {
    }

    private static String occurrenceError(int count, String oldString, boolean replaceAll) {
        if (count == 0) {
            return "Error: String not found in file: '" + oldString + "'";
        }
        if (count > 1 && !replaceAll) {
            return "Error: String '" + oldString + "' appears multiple times. "
                    + "Use replace_all=True to replace all occurrences.";
        }
        return null;
    }

    private static ProvisionerSandboxBackend.EditResult applyReplacement(
            ProvisionerSandboxBackend backend, Replacement r) {
        String replaceMode = r.replaceAll() ? "ALL" : "FIRST";
        try {
            SandboxRuntimeClient client = backend.getClient();
            SandboxRuntimeClient.SandboxWriteResult result = client.strReplaceEditor(
                    "str_replace", r.normalized(), r.oldString(), r.newString(), replaceMode);
            if (!result.success()) {
                return new ProvisionerSandboxBackend.EditResult(
                        result.message() != null ? result.message()
                                : "Error editing file '" + r.filePath() + "'",
                        null, null);
            }
        } catch (RuntimeException exc) {
            return new ProvisionerSandboxBackend.EditResult("Error editing file: " + exc, null, null);
        }
        return new ProvisionerSandboxBackend.EditResult(null, r.normalized(), r.replaceAll() ? r.count() : 1);
    }

    private static int countOccurrences(String text, String needle) {
        if (needle.isEmpty()) {
            return 0;
        }
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    /**
     * 写入文本文件：不存在则创建，已存在则<b>整体替换</b>（create-or-overwrite）。
     *
     * <p>这是对移植源的一处语义校正：原先的 create-only（「File ... already exists」报错）会让模型
     * 「整文件重写」退化为 edit_file 全量贴原文、或 execute rm 后重写，白耗轮次且易失败；
     * deepagents 上游 issue #3731 同题，现行 write_file 已定为「Creates the file if it does not
     * exist; replaces it entirely if it does」，此处对齐。局部修改仍由工具描述与手册引导走
     * {@link ProvisionerSandboxBackend#edit}。
     */
    static ProvisionerSandboxBackend.WriteResult write(ProvisionerSandboxBackend backend,
                                                       String filePath, String content) {
        String normalized;
        try {
            normalized = ProvisionerSandboxBackend.normalizePath(filePath);
        } catch (RuntimeException exc) {
            return new ProvisionerSandboxBackend.WriteResult(
                    "Error: Invalid path '" + filePath + "': " + exc.getMessage(), null);
        }
        if (!backend.canWritePath(normalized)) {
            return new ProvisionerSandboxBackend.WriteResult(
                    "Error: " + SandboxPathRules.permissionError("write", normalized), null);
        }
        if (content == null || !(content instanceof String)) {
            return new ProvisionerSandboxBackend.WriteResult(
                    "Error: write() only supports text content; use upload_files() for binary data", null);
        }
        return writeNormalized(backend, normalized, filePath, content);
    }

    private static ProvisionerSandboxBackend.WriteResult writeNormalized(
            ProvisionerSandboxBackend backend, String normalized, String filePath, String content) {
        try {
            ensureParentDirectory(backend, normalized);
            SandboxRuntimeClient client = backend.getClient();
            SandboxRuntimeClient.SandboxWriteResult result = client.writeFile(normalized, content);
            if (!result.success()) {
                return new ProvisionerSandboxBackend.WriteResult(
                        result.message() != null ? result.message() : "Failed to write file '" + filePath + "'",
                        null);
            }
        } catch (RuntimeException exc) {
            return new ProvisionerSandboxBackend.WriteResult(
                    exc.getMessage() != null ? exc.getMessage() : "Failed to write file '" + filePath + "'", null);
        }
        return new ProvisionerSandboxBackend.WriteResult(null, normalized);
    }

    /**
     * 引擎内部文件放置（覆盖语义，不受 user-data 可写根限制）——供 WorkflowEngine code 节点放置
     * 执行脚本与上游数据注入文件（容器本地 /tmp）。
     *
     * <p>与 {@link ProvisionerSandboxBackend#write(String, String)} 的关键差异是<b>刻意的</b>：write()
     * 的 user-data 守卫是用户工具面（write_file）的产品语义——「用户文件进 user-data 目录」；而沙盒
     * execute 本就持完整 shell 权限，对引擎内部 /tmp 放置套这个守卫不会更安全，只会把失败伪装成执行期的
     * {@code can't open file}（exit=2）；
     * 失败直接抛异常（fail-loud）：引擎写入是执行的前置条件，静默失败会把错误推迟到执行期，
     * 排查成本远高于在写入点报错。
     */
    static void putFile(ProvisionerSandboxBackend backend, String file, String content) {
        String normalized = ProvisionerSandboxBackend.normalizePath(file);
        ensureParentDirectory(backend, normalized);
        SandboxRuntimeClient client = backend.getClient();
        SandboxRuntimeClient.SandboxWriteResult result = client.writeFile(normalized, content);
        if (!result.success()) {
            throw new RuntimeException("putFile failed for '" + file + "': "
                    + (result.message() == null ? "unknown error" : result.message()));
        }
    }

    static void ensureParentDirectory(ProvisionerSandboxBackend backend, String filePath) {
        String root = backend.userDataRoot();
        String rel = filePath.substring(root.length()).replaceAll("^/+", "");
        String[] allParts = rel.split("/");
        if (allParts.length <= 1) {
            return;
        }
        String[] parentParts = Arrays.copyOf(allParts, allParts.length - 1);
        ProvisionerSandboxBackend.ExecuteResponse result =
                backend.execute(SandboxFileScripts.ensureParentCommand(root, parentParts));
        if (result.exitCode() != null && result.exitCode() != 0) {
            throw new PermissionError(result.output() == null || result.output().isEmpty()
                    ? filePath : result.output());
        }
    }

    static byte[] readBinary(ProvisionerSandboxBackend backend, String path, int offset, Integer limit) {
        int[] window = SandboxPathRules.readWindow(offset, limit);
        SandboxRuntimeClient client = backend.getClient();
        SandboxRuntimeClient.SandboxReadFileResult result = client.readFile(
                path, window[0], limit == null ? null : window[1]);
        return normalizeReadContent(result);
    }

    private static byte[] normalizeReadContent(SandboxRuntimeClient.SandboxReadFileResult result) {
        if (result.content() == null){ return new byte[0]; }
        if ("base64".equalsIgnoreCase(result.encoding())){ return java.util.Base64.getDecoder()
            .decode(result.content()); }
        return result.content();
    }
}
