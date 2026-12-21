package com.wenqu.ai.service.sandbox;

import com.wenqu.ai.memory.MemoryBudget;
import com.wenqu.ai.memory.MemoryCappedFilesystem;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.RoutedSandboxFilesystem;
import io.agentscope.harness.agent.filesystem.local.LocalFilesystem;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import lombok.extern.slf4j.Slf4j;

import java.nio.file.Path;
import java.util.Map;
import com.wenqu.ai.service.config.ConfigService;

/**
 * 把记忆从沙箱文件系统里摘出来，钉回 uid 级。
 */
@Slf4j
class SandboxMemoryRouting {

    /** 记忆文件下载上限（MB）：单份 MEMORY.md / 日账远小于此，超了说明读错了对象。 */
    private static final int MEMORY_MAX_FILE_MB = 64;

    private final ConfigService configService;
    private final SandboxPaths paths;

    SandboxMemoryRouting(ConfigService configService, SandboxPaths paths) {
        this.configService = configService;
        this.paths = paths;
    }

    /**
     * 把记忆从沙箱文件系统里摘出来，钉回 uid 级。
     *
     * <p><b>问题是什么</b>：框架的 {@code WorkspaceManager} 用 build 期那份
     * {@link AbstractFilesystem} 读写 {@code MEMORY.md} 与 {@code memory/*.md}；若那份就是沙箱
     * 文件系统，记忆会跟着沙箱作用域走（按工作区或按会话），而钉在
     * {@code user-data/agentscope/{uid}/} 的既有记忆就读不到。
     *
     * <p><b>为什么这样修</b>：框架给的 {@link RoutedSandboxFilesystem} 就是为这件事造的——
     * 类注释原文 *"Prefix-routed filesystem that preserves shell execution on the primary sandbox backend
     * … mount … {@code memory-stores/} routes alongside a SandboxBackedFilesystem without losing
     * {@code shell_execute}"*。把 {@code MEMORY.md} 与 {@code memory/} 两条前缀路由到宿主
     * {@link LocalFilesystem}，其余路径（工作区文件、{@code skills/}）照旧落沙箱，shell 也照旧走主沙箱。
     * 路由后记忆的宿主目录正好是 {@code user-data/agentscope/{uid}/}，既有记忆原样可读。
     *
     * <p><b>为什么不用 CompositeFilesystem</b>：它不实现 {@code execute}，框架的 {@code ShellExecuteTool}
     * 要求 {@code filesystem instanceof AbstractSandboxFilesystem} 才会注册；直接套 composite 会把
     * shell 工具整个弄哑。
     *
     * <p><b>为什么两条前缀各给一个根</b>：路由会把命中的前缀<b>剥掉</b>再交给后端
     * （{@code CompositeFilesystem#routeForPath}：{@code memory/2026-10-18.md} → 后端路径
     * {@code /2026-10-18.md}）。若两条前缀共用一个根，日账会落到 {@code {uid}/2026-10-18.md}，
     * 与 {@code {uid}/memory/2026-10-18.md} 的布局错位。故 {@code MEMORY.md} 路由到 {@code {uid}/}、
     * {@code memory/} 路由到 {@code {uid}/memory/}，剥完前缀正好各归各位。
     *
     * <p>路由装配失败（拿到非法路径等）就退回不路由：记忆落沙箱至少比整轮没有文件系统好。
     */
    AbstractFilesystem memoryRouted(AbstractSandboxFilesystem sandboxFs, String uid, String memoryAgentId) {
        try {
            Path base = paths.memoryRoot(uid, memoryAgentId);
            // MEMORY.md 走带硬上限的文件系统：框架的 consolidation prompt 只是建议，
            // 模型可以写到 57 KB；写入落盘时按 MEMORY.md 容量上限裁掉，注入才不会只剩头尾。
            // 日账是 append-only 原始记录，不裁。
            AbstractFilesystem memoryMdFs =
                    new MemoryCappedFilesystem(base, MEMORY_MAX_FILE_MB, MemoryBudget.maxChars(configService));
            AbstractFilesystem memoryDirFs =
                    new LocalFilesystem(base.resolve("memory"), true, MEMORY_MAX_FILE_MB);
            return new RoutedSandboxFilesystem(sandboxFs,
                    Map.of("/MEMORY.md", memoryMdFs, "/memory/", memoryDirFs));
        } catch (RuntimeException e) {
            log.warn("[SANDBOX] 记忆路由装配失败，本轮记忆仍落沙箱 (uid={}): {}", uid, e.toString());
            return sandboxFs;
        }
    }
}
