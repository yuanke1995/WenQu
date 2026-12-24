package com.wenqu.ai.service.sandbox;

import com.wenqu.ai.service.config.ConfigService;

/**
 * 框架文件系统装配的两个共享依赖（聊天档 scratch、记忆路由）的构造。
 * <p>从 {@link SandboxService} 抽出，避免该类因多引用三个类型越过 ClassFanOutComplexity 上限。
 */
final class SandboxWorkspaceFsDeps {
    final SandboxChatScratch chatScratch;
    final SandboxMemoryRouting memoryRouting;

    SandboxWorkspaceFsDeps(ConfigService configService) {
        SandboxPaths paths = new SandboxPaths(configService);
        this.chatScratch = new SandboxChatScratch(configService, paths);
        this.memoryRouting = new SandboxMemoryRouting(configService, paths);
    }
}
