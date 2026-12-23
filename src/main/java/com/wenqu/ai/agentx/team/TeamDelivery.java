package com.wenqu.ai.agentx.team;

import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.session.SessionService;
import io.agentscope.harness.agent.team.TeamWakeups;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 团队消息的单一投递接线：注册框架公开的 {@link TeamWakeups} 桥（框架 javadoc 明确由「拥有成员
 * 会话的 runtime」注册），把 {@code LocalTeamClient} 的消息、任务指派/完成通知、broadcast 与面板
 * 发消息统一收进 {@link TeamInboxLedger}，再交给 {@link TeamWakeCoordinator} 调度。
 *
 * <p>不依赖 {@code TeamsMiddleware} 的进程内活实例表：冷成员、实例被逐出的成员照常入队与唤醒。
 * 这里不再有「谁喊醒谁」的旁路——所有团队输入只有收件箱一条路。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TeamDelivery {

    private final TeamInboxLedger ledger;
    private final TeamWakeCoordinator coordinator;
    private final SessionService sessionService;

    /** 启动即接替框架默认唤醒桥：所有团队投递走同一份收件箱账本。 */
    @PostConstruct
    void registerWakeupHook() {
        // TeamsMiddleware 类首次加载会把自己的默认钩子注册进静态 TeamWakeups；先触发它加载，
        // 再用我们的桥覆盖，避免首次建团队实例时被默认钩子反覆盖（默认钩子依赖活实例表）。
        try {
            Class.forName("io.agentscope.harness.agent.middleware.TeamsMiddleware");
        } catch (ClassNotFoundException ignored) {
            // 依赖里必然存在；缺失也不阻断注册
        }
        TeamWakeups.register(this::onTeamWakeup);
        log.info("[TEAM-INBOX] TeamWakeups 桥已注册：团队消息统一进收件箱账本");
    }

    /**
     * 框架 TeamWakeups 回调（来自 LocalTeamClient.sendMessage / 任务通知 / broadcast）。
     * 返回 false＝目标会话不存在（例如成员还没 spawn，后续 spawn kickoff 会补齐任务摘要）。
     */
    boolean onTeamWakeup(String teamName, String memberName, String notice) {
        if (teamName == null || teamName.isBlank() || memberName == null || memberName.isBlank()) {
            return false;
        }
        Session target;
        try {
            target = WenquTeamGateway.LEAD.equals(memberName)
                    ? sessionService.sessionById(teamName)
                    : sessionService.findTeamMember(teamName, memberName);
        } catch (Exception e) {
            log.warn("[TEAM-INBOX] 解析投递目标失败 root={} member={}: {}", teamName, memberName, e.toString());
            return false;
        }
        if (target == null || target.getId() == null || target.getId().isBlank()) {
            log.info("[TEAM-INBOX] 目标会话不存在，暂不投递 root={} member={}", teamName, memberName);
            return false;
        }
        String text = notice == null ? "" : notice;
        String[] kindSender = classify(text);
        ledger.deliver(new TeamInboxLedger.Delivery(teamName, target.getId(), memberName,
                kindSender[0], kindSender[1], text, null));
        coordinator.onDeliver(target.getUserId(), target.getId());
        return true;
    }

    /** spawnMemberSession 建好成员后的唯一一次初始投递（对应 DSH spawnTeammate 的初始 prompt）。 */
    public void deliverSpawnKickoff(String uid, String rootSessionId, String memberSessionId,
                                    String memberName, String text) {
        ledger.deliver(new TeamInboxLedger.Delivery(rootSessionId, memberSessionId, memberName,
                "SPAWN", "system", text, "spawn:" + memberSessionId));
        coordinator.onDeliver(uid, memberSessionId);
    }

    /**
     * 框架通知正文没有结构化类型/发送者：按 LocalTeamClient 的固定模板归类，其余一律按成员消息。
     * 仅影响队列投影的展示分类，不影响正文投递。
     */
    static String[] classify(String text) {
        if (text != null && text.startsWith("[team] Task ")) {
            if (text.contains("was assigned to you")){ return new String[]{"ASSIGN", "lead"}; }
            String by = byOf(text);
            if (by != null){ return new String[]{"TASK_SETTLED", by}; }
        }
        return new String[]{"MESSAGE", "lead"};
    }

    private static String byOf(String text) {
        int at = text.indexOf(" by ");
        if (at < 0){ return null; }
        String rest = text.substring(at + 4);
        int nl = rest.indexOf('\n');
        String name = (nl < 0 ? rest : rest.substring(0, nl)).trim();
        int dot = name.indexOf('.');
        if (dot >= 0) { name = name.substring(0, dot).trim(); }
        return name.isBlank() ? null : name;
    }
}
