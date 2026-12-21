package com.wenqu.ai.sandbox;

import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 沙盒流式执行（从 {@link ProvisionerSandboxBackend#executeStreaming} 抽出）。
 *
 * <p><b>为什么不直接流式</b>：runtime（all-in-one-sandbox 镜像）的 {@code /v1/shell/exec} 是同步一次性
 * 返回（async 模式的 wait 也仅在 completed 时给 output），无流式端点；而「后台脱离 + 读文件」
 * 只依赖 shell 的 POSIX 语义与既有的按行读文件端点，镜像零改动。与同步 {@code execute} 的差异
 * 要如实知道：输出经文件中转（语义等价）；超时返回已收到的输出并注明命令可能仍在后台运行。
 *
 * <p><b>命令原文先落盘成脚本、以 {@code /bin/bash <脚本>} 执行</b>——绝不把命令拼进 shell 包装串：
 * 拼接会改写命令末行，heredoc 终止符被尾缀破坏后 shell 会一直等续行输入、挂到超时。
 */
@Slf4j
final class SandboxStreamingExecutor {

    /** 输出增量采样间隔（ms）：粒度权衡——太小打爆 HTTP，太大滚动不"实时"。 */
    private static final long POLL_INTERVAL_MS = 800;
    /** 沙盒内流式输出的临时目录（进程结束/超时后即清理）。 */
    private static final String STREAM_DIR = "/tmp/.wq-stream";
    /** 交给上层留存的全文上限（字符）：留存侧本身落盘只留前 4M 字。 */
    private static final int MAX_FULL_OUTPUT_CHARS = 6 * 1024 * 1024;
    /** 沙盒里「工作目录」的容器内路径（runtime 的 exec 固定在 /home/gem，user-data 才是挂到宿主的目录）。 */
    private static final String WORKSPACE_ROOT = "/home/gem/user-data";

    private final ProvisionerSandboxBackend backend;

    SandboxStreamingExecutor(ProvisionerSandboxBackend backend) {
        this.backend = backend;
    }

    /**
     * 流式执行：命令在沙盒内后台脱离运行（{@code &}），stdout/stderr 全量重定向进 log 文件、
     * 退出码写 exit 标记文件；本方法按行轮询 log 追增量，每片经 {@code outputListener} 实时回调
     * （上层转 SSE {@code tool_output} 事件），返回值仍是完整的 {@link ProvisionerSandboxBackend.ExecuteResponse}
     * （output=全文）。
     */
    ProvisionerSandboxBackend.ExecuteResponse executeStreaming(String command, Integer timeout,
                                                              Consumer<String> outputListener) {
        try {
            SandboxRuntimeClient client = backend.getClient();
            String streamId = UUID.randomUUID().toString().replace("-", "");
            String cmdPath = STREAM_DIR + "/" + streamId + ".sh";
            String logPath = STREAM_DIR + "/" + streamId + ".log";
            String exitPath = STREAM_DIR + "/" + streamId + ".exit";
            String okPath = STREAM_DIR + "/" + streamId + ".ok";
            // ① 同步准备：建目录、清同名残留（顺带确认沙盒可用，失败即返回错误——不静默降级到同步执行）
            ProvisionerSandboxBackend.ExecuteResponse prep = backend.execute("mkdir -p " + STREAM_DIR
                    + " && rm -f " + cmdPath + " " + logPath + " " + exitPath + " " + okPath + " && echo READY");
            if (prep.exitCode() == null || prep.exitCode() != 0) {
                return new ProvisionerSandboxBackend.ExecuteResponse(
                        "Error: 沙盒输出流初始化失败: " + prep.output(), 1, false, true);
            }
            if (!writeScript(client, cmdPath, command)) {
                return new ProvisionerSandboxBackend.ExecuteResponse(
                        "Error: 沙盒命令脚本落盘失败", 1, false, true);
            }
            if (!launch(client, cmdPath, logPath, exitPath, okPath)) {
                return new ProvisionerSandboxBackend.ExecuteResponse(
                        "Error: 沙盒后台执行启动失败", 1, false, true);
            }
            return poll(new PollCtx(client, timeout, logPath, exitPath, cmdPath, okPath, outputListener));
        } catch (RuntimeException exc) {
            log.warn("[SANDBOX] 流式执行失败 thread={}: {}", backend.id(), exc.toString());
            return new ProvisionerSandboxBackend.ExecuteResponse("Error: " + exc, 1, false, true);
        }
    }

    /**
     * 命令原文落盘为脚本（heredoc/多行/引号保真；理由见类注释）。
     * <p>脚本首行先进入工作目录：runtime 的 exec 固定在 /home/gem，而 /home/gem/user-data 才是
     * 挂到宿主的工作区目录。写在脚本里而不是拼命令行，是为了保住 heredoc/多行/引号的原样语义。
     */
    private boolean writeScript(SandboxRuntimeClient client, String cmdPath, String command) {
        String tag = backend.procTag();
        SandboxRuntimeClient.SandboxWriteResult wrote = client.writeFile(cmdPath,
                "cd " + WORKSPACE_ROOT + " || exit 1\n"
                        // 与同步 execute 同一套归属标记：脚本里 export，它起走的一切后代都带着
                        + (tag == null ? "" : "export " + SandboxProcTracker.PROC_TAG_VAR + "=" + tag + "\n")
                        + command);
        return wrote.success();
    }

    /**
     * 后台启动：花括号组后台化，组内先跑命令（2&gt;&amp;1 合并）、再写退出码标记；组输出进 log。
     * <p>启动成功判据 = ok 标记文件落盘（echo BG_OK &gt; ok），不判 stdout 文本：
     * runtime 的 exec 用带 job control 的 shell，秒级命令的完成通知（[1]+ Done …）
     * 会在 BG_OK 之后混进同一响应，任何文本前后缀匹配都会被噪音击穿。
     */
    private boolean launch(SandboxRuntimeClient client, String cmdPath, String logPath,
                           String exitPath, String okPath) {
        String wrapped = "{ { /bin/bash " + cmdPath + " ; } 2>&1; echo $? > " + exitPath + "; } > " + logPath
                + " 2>&1 & echo BG_OK > " + okPath;
        client.execCommand(wrapped, null, false);
        return waitForMarker(client, okPath, 5000);
    }

    /** 流式轮询上下文：客户端/超时/日志与标记路径/输出回调。 */
    private record PollCtx(SandboxRuntimeClient client, Integer timeout, String logPath, String exitPath,
                           String cmdPath, String okPath, Consumer<String> outputListener) {
    }

    /** 轮询：追增量 → 回调；exit 标记出现即完成；总时长受 timeout（缺省 commandTimeoutSeconds）约束。 */
    private ProvisionerSandboxBackend.ExecuteResponse poll(PollCtx ctx) {
        SandboxRuntimeClient client = ctx.client();
        Integer timeout = ctx.timeout();
        String logPath = ctx.logPath();
        String exitPath = ctx.exitPath();
        String cmdPath = ctx.cmdPath();
        String okPath = ctx.okPath();
        Consumer<String> outputListener = ctx.outputListener();
        StringBuilder all = new StringBuilder();
        int linesRead = 0;
        int timeoutSeconds = timeout != null && timeout > 0 ? timeout : backend.commandTimeoutSeconds();
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        Integer exitCode = null;
        boolean timedOut = false;
        while (true) {
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException exc) {
                Thread.currentThread().interrupt();
                timedOut = true;
                break;
            }
            linesRead = drainLines(new DrainCtx(client, logPath, linesRead, all, outputListener, false));
            exitCode = tryReadExitCode(client, exitPath);
            if (exitCode != null){ break; }
            if (System.currentTimeMillis() > deadline) {
                timedOut = true;
                break;
            }
        }
        // 收尾：最后追平一次（命令已结束，进行中的尾行按完整行收掉），清理临时文件
        drainLines(new DrainCtx(client, logPath, linesRead, all, outputListener, true));
        cleanupStream(client, cmdPath, logPath, exitPath, okPath);
        return response(all.toString(), exitCode, timedOut, timeoutSeconds);
    }

    /** 输出截断与超时注记（截断口径与同步 execute 一致：保留尾部 maxOutputBytes）。 */
    private ProvisionerSandboxBackend.ExecuteResponse response(String raw, Integer exitCode,
                                                               boolean timedOut, int timeoutSeconds) {
        String output = raw;
        boolean truncated = false;
        String fullOutput = null;
        byte[] encoded = output.getBytes(StandardCharsets.UTF_8);
        int maxBytes = backend.maxOutputBytes();
        if (encoded.length > maxBytes) {
            fullOutput = output.length() <= MAX_FULL_OUTPUT_CHARS ? output : null;
            output = new String(encoded, encoded.length - maxBytes, maxBytes, StandardCharsets.UTF_8);
            truncated = true;
        }
        if (timedOut) {
            String note = "\n…（等待超时（上限 " + timeoutSeconds + "s），已停止追踪；命令可能仍在沙盒内运行）";
            output = output + note;
            if (fullOutput != null){ fullOutput = fullOutput + note; }
        }
        return new ProvisionerSandboxBackend.ExecuteResponse(output, exitCode, truncated, false, fullOutput);
    }

    /**
     * 追读 log 自 {@code linesRead}（0-based 行号）之后的新增完整行：追加进 {@code all} 并回调
     * {@code outputListener}，返回新的已读行数。只发完整行（以 \n 结尾才算），避免把"正在写的行"
     * 反复重发；{@code forceTail} 用于终局追平——命令已结束，把未完成尾行按完整行收掉。
     */
    /** 增量追读上下文：客户端/日志路径/已读行号/累积缓冲/回调/是否终局追平。 */
    private record DrainCtx(SandboxRuntimeClient client, String logPath, int linesRead, StringBuilder all,
                            Consumer<String> outputListener, boolean forceTail) {
    }

    private static int drainLines(DrainCtx ctx) {
        SandboxRuntimeClient client = ctx.client();
        String logPath = ctx.logPath();
        int linesRead = ctx.linesRead();
        StringBuilder all = ctx.all();
        Consumer<String> outputListener = ctx.outputListener();
        boolean forceTail = ctx.forceTail();
        String chunk;
        try {
            SandboxRuntimeClient.SandboxReadFileResult result = client.readFile(logPath, linesRead, null);
            byte[] raw = result.content() == null ? new byte[0] : result.content();
            chunk = new String(raw, StandardCharsets.UTF_8);
        } catch (RuntimeException exc) {
            if (SandboxPathRules.isMissingFileError(exc)) {
                return linesRead; // log 尚未落盘（启动竞态）：不算失败，下一轮再读
            }
            throw exc;
        }
        if (chunk.isEmpty()){ return linesRead; }
        String[] parts = chunk.split("\n", -1);
        boolean endsNewline = chunk.endsWith("\n");
        int complete;
        if (endsNewline) {
            complete = parts.length - 1; // 尾部空串是最后一个 \n 之后的占位，不是一行
        } else {
            complete = forceTail ? parts.length : parts.length - 1; // 尾行还在写：留到下一轮（保证不漏不重）
        }
        if (complete <= 0){ return linesRead; }
        StringBuilder delta = new StringBuilder();
        for (int i = 0; i < complete; i++){ delta.append(parts[i]).append('\n'); }
        all.append(delta);
        if (outputListener != null){ outputListener.accept(delta.toString()); }
        return linesRead + complete;
    }

    /** 读退出码标记文件：不存在（404）= 命令未结束，返回 null；存在则解析首行整数。 */
    private static Integer tryReadExitCode(SandboxRuntimeClient client, String exitPath) {
        try {
            SandboxRuntimeClient.SandboxReadFileResult result = client.readFile(exitPath, 0, null);
            byte[] raw = result.content() == null ? new byte[0] : result.content();
            String content = new String(raw, StandardCharsets.UTF_8).strip();
            return content.isEmpty() ? null : Integer.valueOf(content.split("\n")[0].strip());
        } catch (RuntimeException exc) {
            if (SandboxPathRules.isMissingFileError(exc)){ return null; }
            throw exc;
        }
    }

    /** 短轮询等待标记文件出现（readFile 404 = 未落盘）：出现即 true，超时/中断为 false。 */
    private static boolean waitForMarker(SandboxRuntimeClient client, String path, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try {
                client.readFile(path, 0, null);
                return true;
            } catch (RuntimeException exc) {
                if (!SandboxPathRules.isMissingFileError(exc)){ throw exc; }
                try {
                    Thread.sleep(200);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return false;
    }

    /** 清理流式临时文件（命令脚本/日志/标记；best-effort：清理失败不影响结果，残留随沙盒回收清理）。 */
    private static void cleanupStream(SandboxRuntimeClient client, String cmdPath, String logPath,
                                      String exitPath, String okPath) {
        try {
            client.execCommand("rm -f " + cmdPath + " " + logPath + " " + exitPath + " " + okPath,
                    Duration.ofSeconds(10), false);
        } catch (RuntimeException ignore) {
            // best-effort cleanup
        }
    }
}
