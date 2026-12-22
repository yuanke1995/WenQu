package com.wenqu.ai.sandbox;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;

/**
 * 沙盒 runtime 的 HTTP 实现（对应参考实现 {@code agent_sandbox} SDK 0.0.30 的
 * {@code Sandbox} 对象暴露的 {@code file.*} / {@code shell.*} 端点表面）。
 *
 * <p>逐字对齐 SDK 的 wire 契约（自 Fern 生成代码提取，端点与字段名一字不改）：
 * <ul>
 *   <li>{@code POST v1/file/read} → {@code data.content} / {@code data.encoding}</li>
 *   <li>{@code POST v1/file/write} → {@code data.file} / {@code data.bytes_written}</li>
 *   <li>{@code POST v1/file/str_replace_editor} → {@code StrReplaceEditorResult}</li>
 *   <li>{@code POST v1/file/list} → {@code data.files[].{path,is_directory,size,modified_time}}</li>
 *   <li>{@code POST v1/file/find} → {@code data.files[]}（字符串路径列表）</li>
 *   <li>{@code GET  v1/file/download?path=} → FileResponse 字节流</li>
 *   <li>{@code POST v1/file/upload} → multipart（{@code file} 文件段 + {@code path} 表单段）</li>
 *   <li>{@code POST v1/shell/exec} → {@code ShellCommandResult.output} / {@code exit_code}</li>
 * </ul>
 *
 * <p>统一响应包装为 {@code {success, message, data, hint}}；枚举取值与 SDK 一致：
 * {@code command} ∈ {view, create, str_replace, insert, undo_edit}、
 * {@code replace_mode} ∈ {ALL, FIRST, LAST}、{@code encoding} ∈ {utf-8, base64, raw}。
 *
 * <h3>必要替换</h3>
 * <ul>
 *   <li>Python {@code agent_sandbox} SDK（httpx 生成的客户端）→ JDK {@link HttpClient} +
 *       fastjson2 手工编解码。SDK 不在本工程 Java 依赖中，故按 wire 契约重建。</li>
 *   <li>{@code ApiError} → {@link SandboxProvisionerException}，且<b>消息格式逐字保持 SDK 的
 *       {@code __str__}</b>（{@code "headers: ..., status_code: N, body: ..."}）：上层
 *       {@code ProvisionerSandboxBackend#isMissingFileError} 依赖其中的 {@code "status_code: 404"}
 *       子串判定「文件不存在」，改格式会静默破坏该分支。</li>
 * </ul>
 *
 * <h3>能力差异（显式标注）</h3>
 * <ul>
 *   <li>SDK 的浏览器 / Jupyter / NodeJS / MCP / 技能 等其余端点面未照搬——本工程消费方
 *       （{@link SandboxRuntimeClient}）只需要文件与 shell 两组。</li>
 *   <li>{@code shell.exec} 的异步会话（{@code async_mode} + {@code v1/shell/wait}）未启用：
 *       与参考实现的同步调用点保持一致。{@code status != completed}（到点回
 *       {@code running} 或 {@code no_change_timeout}，两种都带 output/exit_code 双「没结果」）
 *       单独还原成 {@code notCompleted} 字段带出去，不与「跑完了、没输出」共用一个形状。</li>
 * </ul>
 */
public class AgentSandboxRuntimeClient implements SandboxRuntimeClient {

    private static final String READ_PATH = "/v1/file/read";
    private static final String WRITE_PATH = "/v1/file/write";
    private static final String STR_REPLACE_EDITOR_PATH = "/v1/file/str_replace_editor";
    private static final String LIST_PATH = "/v1/file/list";
    private static final String FIND_PATH = "/v1/file/find";
    private static final String EXEC_PATH = "/v1/shell/exec";

    /**
     * shell 执行在命令超时之外多给的读超时余量：runtime 到点会自己回一份「还在跑」，
     * 这截余量就是留给它回来的窗口——不留，两边同值抢跑，谁赢看运气。
     */
    private static final Duration EXEC_READ_SLACK = Duration.ofSeconds(15);

    private final SandboxHttpTransport transport;
    private final Duration defaultTimeout;

    public AgentSandboxRuntimeClient(String sandboxUrl, String token, Duration defaultTimeout) {
        this.transport = new SandboxHttpTransport(sandboxUrl, token, defaultTimeout);
        this.defaultTimeout = defaultTimeout;
    }

    @Override
    public SandboxReadFileResult readFile(String file, Integer startLine, Integer endLine) {
        JSONObject body = new JSONObject();
        body.put("file", file);
        if (startLine != null) {
            body.put("start_line", startLine);
        }
        if (endLine != null) {
            body.put("end_line", endLine);
        }
        JSONObject payload = transport.postJson(READ_PATH, body, null);
        requireSuccess(payload, "read", file);
        JSONObject data = dataOf(payload);
        if (data == null) {
            return new SandboxReadFileResult(new byte[0], null);
        }
        String content = data.getString("content");
        byte[] bytes = content == null ? new byte[0] : content.getBytes(StandardCharsets.UTF_8);
        return new SandboxReadFileResult(bytes, data.getString("encoding"));
    }

    @Override
    public SandboxWriteResult writeFile(String file, String content) {
        return writeFile(file, content, null);
    }

    @Override
    public SandboxWriteResult writeFile(String file, String content, String encoding) {
        JSONObject body = new JSONObject();
        body.put("file", file);
        body.put("content", content);
        if (encoding != null && !encoding.isEmpty()) {
            body.put("encoding", encoding);
        }
        return writeResultOf(transport.postJson(WRITE_PATH, body, null));
    }

    @Override
    public SandboxWriteResult strReplaceEditor(
            String command, String path, String oldStr, String newStr, String replaceMode) {
        JSONObject body = new JSONObject();
        body.put("command", command);
        body.put("path", path);
        if (oldStr != null) {
            body.put("old_str", oldStr);
        }
        if (newStr != null) {
            body.put("new_str", newStr);
        }
        if (replaceMode != null && !replaceMode.isEmpty()) {
            body.put("replace_mode", replaceMode);
        }
        return writeResultOf(transport.postJson(STR_REPLACE_EDITOR_PATH, body, null));
    }

    @Override
    public SandboxListPathResult listPath(String path, boolean recursive, boolean includeSize) {
        JSONObject body = new JSONObject();
        body.put("path", path);
        body.put("recursive", recursive);
        body.put("include_size", includeSize);
        JSONObject payload = transport.postJson(LIST_PATH, body, null);
        // 「路径不存在」「那是文件不是目录」都回 HTTP 200 + success:false，
        // 只扒 data.files 会把失败读成一个空目录。
        requireSuccess(payload, "list", path);
        JSONObject data = dataOf(payload);
        List<SandboxFileEntry> entries = new ArrayList<>();
        JSONArray files = data == null ? null : data.getJSONArray("files");
        if (files != null) {
            for (int i = 0; i < files.size(); i++) {
                JSONObject item = files.getJSONObject(i);
                if (item == null) {
                    continue;
                }
                entries.add(new SandboxFileEntry(
                        item.getString("path"),
                        Boolean.TRUE.equals(item.getBoolean("is_directory")),
                        item.getLong("size"),
                        item.getString("modified_time")));
            }
        }
        return new SandboxListPathResult(entries);
    }

    @Override
    public SandboxFindFilesResult findFiles(String path, String glob) {
        JSONObject body = new JSONObject();
        body.put("path", path);
        body.put("glob", glob);
        JSONObject data = dataOf(transport.postJson(FIND_PATH, body, null));
        List<String> files = new ArrayList<>();
        JSONArray items = data == null ? null : data.getJSONArray("files");
        if (items != null) {
            for (int i = 0; i < items.size(); i++) {
                String item = items.getString(i);
                if (item != null) {
                    files.add(item);
                }
            }
        }
        return new SandboxFindFilesResult(files);
    }

    @Override
    public Iterable<byte[]> downloadFile(String path, Duration timeout) {
        return transport.download(path, timeout);
    }

    @Override
    public SandboxWriteResult uploadFile(File source, String path) {
        JSONObject payloadJson = transport.uploadMultipart(source, path);
        JSONObject data = dataOf(payloadJson);
        boolean success = payloadJson != null
                && (Boolean.TRUE.equals(payloadJson.getBoolean("success"))
                        || (data != null && Boolean.TRUE.equals(data.getBoolean("success"))));
        String message = payloadJson == null ? null : payloadJson.getString("message");
        if (message == null && data != null) {
            message = data.getString("file_path");
        }
        return new SandboxWriteResult(success, message);
    }

    @Override
    public SandboxExecResult execCommand(String command, Duration timeout, boolean truncate) {
        JSONObject body = new JSONObject();
        body.put("command", command);
        Duration readTimeout;
        if (timeout != null) {
            double seconds = timeout.toMillis() / 1000.0;
            body.put("timeout", seconds);
            // runtime 除了这个总闸，另有一道「输出多少秒没变化就放弃」的闸，缺省 120 秒，
            // 且它同样是请求字段：必须抬到调用方要的上限，否则 runtime 会在
            // 输出静默满 120 秒时提前放弃，模型显式传的 timeout 只有一半说话权。
            body.put("no_change_timeout", seconds);
            // 读超时比命令超时多等一截：两边同值时谁先到点是掷骰子，Java 侧可能先炸。
            readTimeout = timeout.plus(EXEC_READ_SLACK);
        } else {
            readTimeout = defaultTimeout;
        }
        body.put("truncate", truncate);
        JSONObject data = dataOf(transport.postJson(EXEC_PATH, body, readTimeout));
        if (data == null) {
            return new SandboxExecResult(null, null, true, null);
        }
        // 服务端语义：output / exit_code 仅在 status=completed 时有值；到点没跑完回的是
        // status=running（请求的总闸）或 status=no_change_timeout（输出静默闸）+ 两个「没结果」。
        // 判据按「不等于 completed」收，别只认某一种 status，否则会漏掉 no_change_timeout。
        String status = data.getString("status");
        boolean notCompleted = !"completed".equalsIgnoreCase(status);
        Integer exitCode = data.getInteger("exit_code");
        // 负数是 runtime 自己「这一趟没拿到码」的哨兵（no_change_timeout 回 -1），
        // 不是 shell 退出码（真码 0-255）。原样带上去，模型看到的就是一行孤零零的
        // 「Exit code: -1」，长得跟「命令自己返回了 -1」一模一样，分不清是崩了还是被切了。
        if (exitCode != null && exitCode < 0) {
            exitCode = null;
        }
        return new SandboxExecResult(data.getString("output"), exitCode, notCompleted, status);
    }

    /** 统一响应包装的 {@code data} 载荷（对应 SDK 的 {@code response.data}）。 */
    /**
     * runtime 对失败回的是 <b>HTTP 200 + {@code success:false}</b>，不认这一层就会把失败读成结果：
     * 读不存在的文件＝「空文件、成功」，列不存在的目录＝「空目录、成功」。
     * <p>{@code not_found} 必须还原成 {@link FileNotFoundError}：流式执行那三处轮询
     * （{@code drainLines} / {@code tryReadExitCode} / {@code waitForMarker}）都靠它判「标记文件还没落盘」，
     * 换成其它异常会把轮询直接打断。
     */
    private static void requireSuccess(JSONObject payload, String label, String path) {
        if (payload != null && Boolean.TRUE.equals(payload.getBoolean("success"))) {
            return;
        }
        JSONObject data = payload == null ? null : payload.getJSONObject("data");
        String message = data != null && data.getString("message") != null
                ? data.getString("message")
                : (payload == null ? "empty response" : payload.getString("message"));
        if (data != null && "not_found".equals(data.getString("error_type"))) {
            throw new FileNotFoundError(path);
        }
        throw new SandboxProvisionerException(
                "沙盒 " + label + " 失败（" + path + "）：" + message);
    }

    private static JSONObject dataOf(JSONObject payload) {
        return payload == null ? null : payload.getJSONObject("data");
    }

    private static SandboxWriteResult writeResultOf(JSONObject payload) {
        boolean success = payload != null && Boolean.TRUE.equals(payload.getBoolean("success"));
        return new SandboxWriteResult(success, payload == null ? null : payload.getString("message"));
    }

}
