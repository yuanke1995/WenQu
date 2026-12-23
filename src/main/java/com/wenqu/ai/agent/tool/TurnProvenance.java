package com.wenqu.ai.agent.tool;

import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.service.chat.TurnSource;

/**
 * 顶层真人轮判定（对齐 DSH {@code requireDirectHuman}）：模型工具建目标、开轮前模式门只认这一档。
 * <p>fail-closed：来源为空视作网页用户轮（{@code ChatTurnLauncher} 不填 source）；
 * 游客/API Key/定时/工作流/评测/子智能体分支/团队成员轮/重发/插话一律不算。
 *
 * @author yuanke
 */
public final class TurnProvenance {

    private TurnProvenance() {
    }

    public static boolean isDirectHuman(ChatCommand cmd) {
        if (cmd == null) {
            return false;
        }
        String source = cmd.getSource();
        if (source != null && !source.isBlank() && !TurnSource.USER.equals(source)) {
            return false;
        }
        if (cmd.isGuestMode() || cmd.isApiKey()) {
            return false;
        }
        if (cmd.getSubagentDepth() > 0 || cmd.getWfDepth() > 0) {
            return false;
        }
        if (cmd.getMemberSessionId() != null && !cmd.getMemberSessionId().isBlank()) {
            return false;
        }
        return !cmd.isRegenerate() && !cmd.isFromSteer();
    }
}
