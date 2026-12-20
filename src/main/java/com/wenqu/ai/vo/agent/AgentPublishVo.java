package com.wenqu.ai.vo.agent;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 智能体公开分享配置。
 *
 * <p>三种返回形状在原实现里各不相同，这里用密封接口 + 两个 record 保持逐键一致：
 * <ul>
 *   <li>{@link Summary}：未发布（只有开关与能力位）与发布结果（额外带 token/modelRef）共用，
 *       空值键按 {@code NON_NULL} 省略；</li>
 *   <li>{@link State}：查询已发布配置，额外带访问统计，且 {@code lastVisitAt} 即使为 null 也保留该键。</li>
 * </ul>
 */
public sealed interface AgentPublishVo permits AgentPublishVo.Summary, AgentPublishVo.State {

    /** 未发布 / 发布结果：token 与 modelRef 为空时省略。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Summary(
            boolean enabled,
            boolean mcpEnabled,
            boolean guestImages,
            boolean guestFiles,
            boolean variables,
            List<String> guestMcpServers,
            String token,
            String modelRef) implements AgentPublishVo {
    }

    /** 已发布配置查询：带访问统计（lastVisitAt 为 null 时保留键）。 */
    record State(
            boolean enabled,
            boolean mcpEnabled,
            boolean guestImages,
            boolean guestFiles,
            boolean variables,
            List<String> guestMcpServers,
            String token,
            String modelRef,
            Integer visitCount,
            LocalDateTime lastVisitAt) implements AgentPublishVo {
    }
}
