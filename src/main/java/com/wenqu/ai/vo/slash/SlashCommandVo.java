package com.wenqu.ai.vo.slash;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 斜杠命令目录项（前端 / 面板渲染与发送前匹配用）。
 *
 * @param name            命令名（不含 /）
 * @param aliases         别名列表
 * @param title           面板展示名
 * @param description     一句话说明
 * @param argsHint        参数提示（空串=无参数）
 * @param executor        执行端（server=服务端；P0 仅下发服务端命令）
 * @param requiresSession 是否需要当前会话
 * @param mutates         是否修改持久化状态
 * @param icon            图标键（前端映射到具体图标）
 * @author yuanke
 */
@Schema(description = "斜杠命令目录项")
public record SlashCommandVo(
        @Schema(description = "命令名（不含 /）") String name,
        @Schema(description = "别名列表") List<String> aliases,
        @Schema(description = "面板展示名") String title,
        @Schema(description = "一句话说明") String description,
        @Schema(description = "参数提示，空=无参数") String argsHint,
        @Schema(description = "执行端：server=服务端") String executor,
        @Schema(description = "是否需要当前会话") boolean requiresSession,
        @Schema(description = "是否修改持久化状态") boolean mutates,
        @Schema(description = "图标键") String icon) {
}
