package com.wenqu.ai.agent.slash;

import java.util.List;
import com.wenqu.ai.vo.slash.SlashCommandVo;

/**
 * 一条斜杠命令的注册元数据与处理器。
 *
 * @param name           命令名（不含 /，如 team）
 * @param aliases        别名（如 团队）
 * @param title          面板展示名（中文）
 * @param description    一句话说明
 * @param argsHint       参数提示（空=无参数）
 * @param requiresSession 是否必须带会话执行
 * @param mutates        是否修改持久化状态（生成中拒绝）
 * @param icon           前端图标键（可空）
 * @param handler        处理器
 * @author yuanke
 */
public record SlashCommandDefinition(
        String name,
        List<String> aliases,
        String title,
        String description,
        String argsHint,
        boolean requiresSession,
        boolean mutates,
        String icon,
        SlashCommandHandler handler) {

    public SlashCommandDefinition {
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
    }

    /** 下发前端的目录项（不含 handler 与内部标记）。 */
    public SlashCommandVo toVo() {
        return new SlashCommandVo(name, aliases, title, description, argsHint,
                "server", requiresSession, mutates, icon);
    }
}
