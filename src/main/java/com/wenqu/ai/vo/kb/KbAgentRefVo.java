package com.wenqu.ai.vo.kb;

/** 绑定了该知识库的智能体（bindingKind=绑定方式）。 */
public record KbAgentRefVo(
        String id,
        String name,
        String icon,
        String description,
        Integer isBuiltin,
        String bindingKind) {
}
