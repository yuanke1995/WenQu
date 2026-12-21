package com.wenqu.ai.sandbox;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import lombok.extern.slf4j.Slf4j;

/**
 * 沙盒命令执行（从 {@link ProvisionerSandboxBackend#execute(String, Integer)} 抽出）。
 */
@Slf4j
final class ProvisionerSandboxCommandOps {

    /** 交给上层留存的全文上限（字符）：留存侧本身落盘只留前 4M 字，再大拿着也只是把整块老生代占在这一轮上。 */
    private static final int MAX_FULL_OUTPUT_CHARS = 6 * 1024 * 1024;

    private ProvisionerSandboxCommandOps() {
    }

    static ProvisionerSandboxBackend.ExecuteResponse execute(
            ProvisionerSandboxBackend backend, String command, Integer timeout, String tag) {
        try {
            SandboxRuntimeClient client = backend.getClient();
            Duration t = timeout == null ? null : Duration.ofSeconds(timeout);
            SandboxRuntimeClient.SandboxExecResult result =
                    client.execCommand(backend.inWorkspace(command, tag), t, false);
            if (result.notCompleted()) {
                // runtime 到点说的是「这一趟没等到结果」：命令仍在容器里活着，
                // 只是它不再等了。所以这句话必须同时
                // 劝住「当成失败重跑」：重跑等于把同一件事做两遍，还会和活着的那条互相覆盖产物。
                return new ProvisionerSandboxBackend.ExecuteResponse(
                        notCompletedText(timeout, result.status()), null, false);
            }
            return buildResponse(backend, result);
        } catch (RuntimeException exc) {
            // infraError=true：异常来自「连不上/调用沙盒失败」这层，而非命令本身跑失败
            // 退出码留 null（这一步根本没执行，报 1 会被读成「命令跑了、返回 1」）；
            // 语义由下面这句话承担，工具层把 null 统一记成「没跑完」。
            log.warn("[SANDBOX] 执行失败 thread={}: {}", backend.threadId(), exc.toString());
            return new ProvisionerSandboxBackend.ExecuteResponse(
                    "沙盒不可达，这条命令没有真正执行（不是命令本身失败，重试这条命令也没用）："
                    + exc, null, false, true);
        }
    }

    private static ProvisionerSandboxBackend.ExecuteResponse buildResponse(
            ProvisionerSandboxBackend backend, SandboxRuntimeClient.SandboxExecResult result) {
        String output = result.output() == null ? "" : result.output();
        Integer exitCode = result.exitCode();
        boolean truncated = false;
        String fullOutput = null;
        byte[] encoded = output.getBytes(StandardCharsets.UTF_8);
        int maxOutputBytes = backend.maxOutputBytes();
        if (encoded.length > maxOutputBytes) {
            fullOutput = output.length() <= MAX_FULL_OUTPUT_CHARS ? output : null;
            output = new String(encoded, 0, maxOutputBytes, StandardCharsets.UTF_8);
            truncated = true;
        }
        return new ProvisionerSandboxBackend.ExecuteResponse(output, exitCode, truncated, false, fullOutput);
    }

    /**
     * 「这一趟没等到结果」这句话（给模型看的，也是工具卡上唯一的解释）。
     *
     * <p>按 runtime 的原词分档：两种到点的原因不同、下一步该怎么走也不同。合成一句
     * 「命令没跑完」的话，模型只能猜，可能把跑成功的命令当成失败重跑。
     */
    private static String notCompletedText(Integer timeout, String status) {
        if ("no_change_timeout".equalsIgnoreCase(status)) {
            // timeout 为 null 时是框架文件工具那批不带超时的调用，此时生效的是 runtime 缺省的 120 秒。
            return "命令静默了 " + (timeout == null ? "120" : timeout)
                    + " 秒（一个新字节都没吐），沙盒放弃了等待；这一步没拿到退出码。"
                    + "命令本身仍在容器里继续跑，不是失败、也没被杀掉——别整条重跑，重跑会和还活着的那条互相覆盖产物。"
                    + "要拿到结果：让它边跑边吐进度（python 加 -u、print 后 flush，别用 `| tail`、`| grep` 这类把输出攒到进程结束才吐的管道），"
                    + "或者放到后台跑、再轮询它落盘的产物。";
        }
        if ("running".equalsIgnoreCase(status)) {
            return "命令未在 " + (timeout == null ? "追踪窗口" : timeout + " 秒")
                    + "内跑完，这一步没拿到退出码。命令仍在容器里继续跑（没被杀），别整条重跑。"
                    + "要么把 timeout 传大一点再等它，要么放到后台跑、再轮询它落盘的产物。";
        }
        return "沙盒没等到这条命令的结果（status=" + status + "），这一步没拿到退出码。"
                + "命令可能仍在容器里跑，先查它已经落盘的产物，别急着重跑整条。";
    }
}
