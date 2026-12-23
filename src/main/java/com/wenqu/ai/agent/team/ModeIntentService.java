package com.wenqu.ai.agent.team;

import org.springframework.stereotype.Service;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.tool.TurnProvenance;
import com.wenqu.ai.service.session.SessionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 开轮前模式门（仅团队 + 计划）：在轮锁内、引擎构建本轮实例之前生效。
 * <ul>
 *   <li>团队：命中短语或显式 {@code teamMode} 且未开启 → 调 {@link AgentTeamService#setEnabled}</li>
 *   <li>计划：命中短语或显式 {@code planMode} → 本轮命令置 {@code planMode=true}</li>
 * </ul>
 * 仅对顶层真人用户轮生效（{@link TurnProvenance#isDirectHuman}）；失败不阻断问答。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ModeIntentService {

    private final AgentTeamService teamService;
    private final SessionService sessionService;

    /** 本轮门的执行结果。 */
    public record Result(boolean teamJustEnabled, boolean teamFailed, ChatCommand command) {
    }

    public Result applyForTurn(ChatCommand cmd) {
        if (cmd == null || !TurnProvenance.isDirectHuman(cmd)) {
            return new Result(false, false, cmd);
        }
        String sid = cmd.getSessionId();
        String uid = cmd.getUserId();
        if (sid == null || sid.isBlank() || uid == null || uid.isBlank()) {
            return new Result(false, false, cmd);
        }
        String question = cmd.getQuestion();
        boolean wantTeam = cmd.isTeamModeRequested() || ModeIntentDetector.teamIntent(question);
        boolean wantPlan = cmd.isPlanMode() || ModeIntentDetector.planIntent(question);
        ChatCommand effective = cmd;
        if (wantPlan && !cmd.isPlanMode()) {
            effective = cmd.toBuilder().planMode(true).build();
        }
        boolean teamJust = false;
        boolean teamFailed = false;
        if (wantTeam) {
            try {
                if (!sessionService.isTeamEnabled(sid)) {
                    teamService.setEnabled(uid, sid, true, false);
                    teamJust = true;
                    log.info("[TEAM-INTENT] 开轮前开启团队 session={} user={}", sid, uid);
                }
            } catch (RuntimeException e) {
                teamFailed = true;
                log.warn("[TEAM-INTENT] 开启团队失败，按普通轮继续 session={}: {}", sid, e.toString());
            }
        }
        return new Result(teamJust, teamFailed, effective);
    }
}
