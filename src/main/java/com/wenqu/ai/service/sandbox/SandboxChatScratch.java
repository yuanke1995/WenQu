package com.wenqu.ai.service.sandbox;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.stream.Stream;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.memory.MemoryBudget;
import com.wenqu.ai.memory.MemoryCappedFilesystem;
import com.wenqu.ai.service.config.ConfigService;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.CompositeFilesystem;
import io.agentscope.harness.agent.filesystem.local.LocalFilesystem;
import lombok.extern.slf4j.Slf4j;

/**
 * 聊天档宿主临时目录：文件系统装配与超期清理。
 */
@Slf4j
class SandboxChatScratch {

    /** 记忆文件下载上限（MB）：单份 MEMORY.md / 日账远小于此，超了说明读错了对象。 */
    private static final int MEMORY_MAX_FILE_MB = 64;

    private final ConfigService configService;
    private final SandboxPaths paths;
    /** 聊天档 scratch 目录只在首次使用时说一次，避免每轮刷日志。 */
    private volatile boolean scratchDirLogged;

    SandboxChatScratch(ConfigService configService, SandboxPaths paths) {
        this.configService = configService;
        this.paths = paths;
    }

    AbstractFilesystem chatScratchFilesystem(String sessionId, String uid) {
        return chatScratchFilesystem(sessionId, uid, null);
    }

    /**
     * 聊天档文件系统：宿主上的会话级临时目录，不建容器、不执行命令。
     *
     * <p>为什么需要它：没有工作区的普通问答不应该为了「可能用到文件工具」而先付 3 秒建沙盒。
     * 但文件工具本身仍要可用（静态 demo / 清单 / 表格都能直接落盘），所以给一个受限的本地目录：
     * <ul>
     *   <li>根目录按 {@code user-data/chat-scratch/{uid}/{sessionId}} 隔离，写操作被
     *       {@link LocalFilesystem} 的 SANDBOXED 模式锚定在根内；</li>
     *   <li>MEMORY.md 与 memory/ 仍路由到 uid 级宿主目录，记忆注入/落盘行为不变；</li>
     *   <li>它不是 {@code AbstractSandboxFilesystem}，框架的 ShellExecuteTool 因此不会注册——
     *       「聊天档不执行命令」不是靠执行期拒绝，而是压根没有这把工具。</li>
     * </ul>
     * 需要命令/构建的会话走工作区档（见 {@code FrameworkSessions} 的沙盒分支）。
     */
    /** 带智能体记忆域的重载（对外能力第二批）：memoryAgentId 非空 = 记忆路由到智能体专属根 */
    AbstractFilesystem chatScratchFilesystem(String sessionId, String uid, String memoryAgentId) {
        if (sessionId == null || sessionId.isBlank() || uid == null || uid.isBlank()) {
            return null;
        }
        try {
            Path root = paths.chatScratchRoot().resolve(uid).resolve(sessionId);
            Files.createDirectories(root);
            if (!scratchDirLogged) {
                scratchDirLogged = true;
                log.info("[SANDBOX] 聊天档 scratch 目录: {}（多副本请确保为共享卷）",
                        paths.chatScratchRoot().toAbsolutePath());
            }
            LocalFilesystem scratch = new HiddenRuntimeFilesystem(root, true, 64);
            Path memRoot = paths.memoryRoot(uid, memoryAgentId);
            AbstractFilesystem memoryMd = new MemoryCappedFilesystem(
                    memRoot, MEMORY_MAX_FILE_MB, MemoryBudget.maxChars(configService));
            AbstractFilesystem memoryDir = new LocalFilesystem(
                    memRoot.resolve("memory"), true, MEMORY_MAX_FILE_MB);
            return new CompositeFilesystem(scratch, Map.of(
                    "/MEMORY.md", memoryMd,
                    "/memory/", memoryDir));
        } catch (Exception e) {
            // 文件系统装配失败不该让整轮失败：退回无文件工具，正文问答照常
            log.warn("[SANDBOX] 聊天档临时目录装配失败，本轮不挂文件工具 (session={}): {}",
                    sessionId, e.getMessage());
            return null;
        }
    }

    /**
     * 清理聊天档宿主临时目录：按会话目录的最后修改时间，删掉超过
     * {@code cleanup.tempFileRetentionDays}（临时件档）的整棵目录（含用户空壳）。返回删除的会话目录数。
     *
     * <p>为什么必须定时清：聊天档不建容器，但每会话仍会落一个本地目录；不回收就会随会话数
     * 无限增长。只删「超期且非最近写入」的目录，活动会话在写文件时 mtime 会被刷新。
     */
    int cleanupChatScratch() {
        int days = configService.getInt("cleanup.tempFileRetentionDays",
                ConfigDefaults.CLEANUP_TEMP_FILE_RETENTION_DAYS);
        if (days <= 0) {
            return 0;
        }
        Path root = paths.chatScratchRoot();
        if (!Files.isDirectory(root)) {
            return 0;
        }
        long cutoff = System.currentTimeMillis() - days * 24L * 3600_000L;
        int removed = 0;
        try (Stream<Path> uids = Files.list(root)) {
            for (Path uidDir : uids.toList()) {
                removed += cleanupUserDir(uidDir, cutoff);
            }
        } catch (Exception e) {
            log.warn("[SANDBOX] 聊天档临时目录清理失败（下次节拍重试）: {}", e.toString());
        }
        if (removed > 0) {
            log.info("[SANDBOX] 聊天档临时目录清理 {} 个（保留 {} 天）", removed, days);
        }
        return removed;
    }

    private int cleanupUserDir(Path uidDir, long cutoff) throws IOException {
        if (!Files.isDirectory(uidDir)) {
            return 0;
        }
        int removed = 0;
        try (Stream<Path> sessions = Files.list(uidDir)) {
            for (Path sessionDir : sessions.toList()) {
                if (!Files.isDirectory(sessionDir)) {
                    continue;
                }
                long mtime = Files.getLastModifiedTime(sessionDir).toMillis();
                if (mtime > cutoff) {
                    continue;
                }
                deleteRecursively(sessionDir);
                removed++;
            }
        }
        try (Stream<Path> left = Files.list(uidDir)) {
            if (left.findAny().isEmpty()) {
                Files.deleteIfExists(uidDir);
            }
        }
        return removed;
    }

    private static void deleteRecursively(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
