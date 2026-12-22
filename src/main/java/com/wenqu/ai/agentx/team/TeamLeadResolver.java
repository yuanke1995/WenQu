package com.wenqu.ai.agentx.team;

import java.util.List;
import org.springframework.stereotype.Component;
import com.wenqu.ai.service.user.UserIdentityService;
import io.agentscope.harness.agent.filesystem.remote.store.StoreItem;
import lombok.extern.slf4j.Slf4j;

/**
 * 团队 lead 智能体解析：会话行不再锁定作答智能体，团队 meta.leadRef 才是本团队真正的 lead。
 *
 * <p>根会话被团队消息唤醒时，TeamWakeService 必须用 lead 身份起一轮（而不是平台默认智能体），
 * 否则会以错误的人设/权限档执行，甚至把本该自动放行的团队工具弹成待审批。
 *
 * @author yuanke
 */
@Component
@Slf4j
public class TeamLeadResolver {
    private final UserIdentityService userIdentityService;
    private final WenquMysqlBaseStore store;

    public TeamLeadResolver(UserIdentityService userIdentityService, WenquMysqlBaseStore store) {
        this.userIdentityService = userIdentityService;
        this.store = store;
    }

    public String resolve(String uid, String rootSessionId) {
        try {
            return userIdentityService.asUser(uid == null ? "" : uid, () -> {
                StoreItem meta = store.get(List.of("teams", WenquTeamGateway.namespace(),
                        WenquTeamGateway.teamName(rootSessionId)), "meta");
                Object lead = meta == null ? null : meta.value().get("leadRef");
                return lead == null ? null : String.valueOf(lead);
            });
        } catch (Exception e) {
            log.warn("[TEAM] 读取团队 lead 失败 session={}: {}", rootSessionId, e.toString());
            return null;
        }
    }
}
