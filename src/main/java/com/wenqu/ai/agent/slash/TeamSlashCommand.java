package com.wenqu.ai.agent.slash;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.teamapi.TeamWebService;
import lombok.RequiredArgsConstructor;

/**
 * {@code /team}：开启当前会话的智能体团队（不保留 on/off 参数；关闭走输入框里的团队 chip 或面板开关）。
 * <p>写路径与团队面板按钮同一条（{@link TeamWebService#setEnabled(String, String, boolean)}），
 * 归属校验与重建实例逻辑一行不抄；本类只做文案与成员会话拦截。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class TeamSlashCommand implements SlashCommandProvider {

    private final TeamWebService teamWebService;
    private final SessionService sessionService;

    @Override
    public SlashCommandDefinition definition() {
        return new SlashCommandDefinition("team", List.of("团队"), "智能体团队",
                "开启当前会话的智能体团队", "", true, true, "team", this::handle);
    }

    private SlashCommandResult handle(SlashCommandContext ctx, String rawArgs) {
        String args = rawArgs == null ? "" : rawArgs.trim();
        if (!args.isEmpty()) {
            return SlashCommandResult.error("用法：/team（无需参数，删除输入框里的团队 chip 即关闭）");
        }
        String sid = ctx.sessionId();
        Session session = sessionService.sessionById(sid);
        if (session != null && SessionService.KIND_TEAM.equals(session.getKind())) {
            return SlashCommandResult.error("团队成员会话不支持切换团队模式");
        }
        teamWebService.setEnabled(ctx.uid(), sid, true);
        return SlashCommandResult.success("已开启智能体团队", Map.of("team", true));
    }
}
