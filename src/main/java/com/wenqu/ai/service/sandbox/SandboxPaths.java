package com.wenqu.ai.service.sandbox;

import java.nio.file.Path;
import com.wenqu.ai.memory.MemoryPaths;
import com.wenqu.ai.service.config.ConfigService;

/**
 * 沙盒相关宿主目录解析（记忆根、聊天档临时目录根）。
 */
class SandboxPaths {

    /**
     * 框架状态目录（框架的 workspace 根）。记忆就钉在这下面按 uid 分开——
     * 与 {@code AgentscopeChatEngine#buildAgent} 里 {@code .workspace(stateDir)} 同一个键同一份默认值，
     * 那边改了这里必须跟着改，否则「Path 口径」和「文件系统口径」又会对不上。
     */
    private static final String KEY_STATE_DIR = MemoryPaths.STATE_DIR_KEY;
    private static final String STATE_DIR_DEFAULT = MemoryPaths.STATE_DIR_DEFAULT;

    private final ConfigService configService;

    SandboxPaths(ConfigService configService) {
        this.configService = configService;
    }

    /**
     * 记忆根：{@code stateDir/{uid}}。与 {@code WorkspaceManager#getMemoryDir} 的 Path 口径
     * （{@code workspace.resolve(uid).resolve("memory")}）落在同一处，两套访问才对得上。
     */
    Path memoryRoot(String uid) {
        return memoryRoot(uid, null);
    }

    /** 记忆根：memoryAgentId 非空 = 智能体专属根 {stateDir}/{uid}/agents/{agentId}（与 MemoryPaths.agentRoot 同一口径） */
    Path memoryRoot(String uid, String memoryAgentId) {
        String raw = configService.get(KEY_STATE_DIR);
        if (raw == null || raw.isBlank()) {
            raw = STATE_DIR_DEFAULT;
        }
        Path p = Path.of(raw).resolve(uid);
        if (memoryAgentId != null && !memoryAgentId.isBlank()) {
            // agentId 是平台生成的标识串（UUID/雪花），与 MemoryPaths.requireUid 同一白名单防 ../ 穿越
            if (!memoryAgentId.matches("[A-Za-z0-9_@.\\-]+")) {
                throw new IllegalArgumentException("非法的智能体记忆目录: " + memoryAgentId);
            }
            p = p.resolve("agents").resolve(memoryAgentId);
        }
        return p;
    }

    /** 聊天档宿主临时目录根：多副本部署必须把它指到共享卷，否则同一会话切副本会看不到文件。 */
    Path chatScratchRoot() {
        String raw = configService.get("chat.scratchDir");
        if (raw == null || raw.isBlank()) {
            raw = "user-data/chat-scratch";
        }
        return Path.of(raw);
    }
}
