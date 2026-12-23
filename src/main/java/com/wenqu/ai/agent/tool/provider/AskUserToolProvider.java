package com.wenqu.ai.agent.tool.provider;

import java.util.List;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.tool.SideEffect;
import com.wenqu.ai.agent.tool.ToolDescriptor;
import com.wenqu.ai.agent.tool.ToolFamily;
import com.wenqu.ai.agent.tool.ToolFamilyProvider;
import com.wenqu.ai.agent.tool.ToolMountContext;

/**
 * 内置工具族：只剩 askUser（人在回路）。
 * <p>
 * 提问卡由框架原生 {@code AskUserTool} 承载（{@code WenquAgentxToolCatalog} 按本族声明挂载），
 * 旧的 Spring AI 阻塞版提问工具已随单一引擎收敛退役；本类只保留描述符、能力开关与智能体白名单判据：
 * 清单页、卡片名、权限分级与提示词分工都从这一份声明读取。
 * <p>
 * guestAllowed=true 照旧：免登录分享会话仍把内置项留给访客（配合知识检索）。
 * askUser 的 sideEffect 记为 PURE 是有意的——它不改变世界，只是把人拉回这一轮。
 */
@Component
public class AskUserToolProvider implements ToolFamilyProvider {

    @Override
    public ToolFamily family() {
        return ToolFamily.ASK_USER;
    }

    @Override
    public List<ToolDescriptor> descriptors() {
        return List.of(
                // 提问卡是「人在回路」那一件：分支轮没有观众，等不到答复，故带 viewerRequired
                desc("askUser", "向用户提问（人在回路）", "向用户提问", "向你提出问题（可多选的题会标出），点选或输入答案后继续回答", true));
    }

    private static ToolDescriptor desc(String name, String label, String cardLabel, String cardHint,
                                       boolean viewerRequired) {
        return new ToolDescriptor(name, ToolFamily.ASK_USER, label, cardLabel, cardHint,
                SideEffect.PURE, null, true, false, viewerRequired);
    }

    /**
     * 两道闸都要过：工具总闸 + 智能体三态；再叠智能体的「具体项」白名单
     * （agent.builtinTools：null=全要，否则只挂选中的那几个）。
     * <p>askUser 也在白名单里跟着走——这条判据同时被提示词的「人机协同三入口」段查询：
     * 提问卡没被选中时那一行不该写给模型，否则模型会对着不存在的工具连环空转。
     */
    @Override
    public boolean exposes(ToolDescriptor d, ToolMountContext mc) {
        return ToolFamilyProvider.super.exposes(d, mc) && mc.selectedByAgent(family(), d.name());
    }
}
