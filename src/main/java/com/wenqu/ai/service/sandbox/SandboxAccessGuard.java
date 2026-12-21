package com.wenqu.ai.service.sandbox;

import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.session.SessionWorkspaceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 沙盒开关与文件栏可用性判定。 */
@Component
@RequiredArgsConstructor
public class SandboxAccessGuard {
    private final ConfigService configService;
    private final SessionWorkspaceService sessionWorkspace;

    /** 与工作流沙盒节点同一开关：关闭时沙盒 API 的浏览/运行端点 fail-closed 拒绝。 */
    public boolean enabled() {
        return configService.getBoolean("tool.sandbox.enabled");
    }

    /** 文件栏是否可用：沙盒开关关掉时，本机会话目录仍要能浏览/下载。 */
    public boolean fileApiEnabled(String sessionId) {
        return enabled() || (sessionWorkspace != null && sessionWorkspace.existingLocal(sessionId) != null);
    }
}
