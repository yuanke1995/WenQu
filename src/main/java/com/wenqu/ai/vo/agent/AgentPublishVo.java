package com.wenqu.ai.vo.agent;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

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
@Schema(description = "智能体公开分享配置（未发布/发布结果/已发布查询三种形状）")
public sealed interface AgentPublishVo permits AgentPublishVo.Summary, AgentPublishVo.State {

    /** 未发布 / 发布结果：token 与 modelRef 为空时省略。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "未发布或发布结果（token/modelRef 为空时省略）")
    record Summary(
            @Schema(description = "是否启用公开分享") boolean enabled,
            @Schema(description = "是否开放 MCP 端点") boolean mcpEnabled,
            @Schema(description = "游客是否可用图片理解") boolean guestImages,
            @Schema(description = "游客是否可上传文件") boolean guestFiles,
            @Schema(description = "是否开放变量传递") boolean variables,
            @Schema(description = "游客可用的 MCP 服务名单") List<String> guestMcpServers,
            @Schema(description = "分享令牌（游客访问凭据；未发布时省略）") String token,
            @Schema(description = "游客对话使用的模型引用（空=跟随智能体；未发布时省略）") String modelRef) implements AgentPublishVo {
    }

    /** 已发布配置查询：带访问统计（lastVisitAt 为 null 时保留键）。 */
    @Schema(description = "已发布配置查询（额外带访问统计）")
    record State(
            @Schema(description = "是否启用公开分享") boolean enabled,
            @Schema(description = "是否开放 MCP 端点") boolean mcpEnabled,
            @Schema(description = "游客是否可用图片理解") boolean guestImages,
            @Schema(description = "游客是否可上传文件") boolean guestFiles,
            @Schema(description = "是否开放变量传递") boolean variables,
            @Schema(description = "游客可用的 MCP 服务名单") List<String> guestMcpServers,
            @Schema(description = "分享令牌（游客访问凭据）") String token,
            @Schema(description = "游客对话使用的模型引用（空=跟随智能体）") String modelRef,
            @Schema(description = "累计访问次数") Integer visitCount,
            @Schema(description = "最近一次访问时刻（从未访问为 null）") LocalDateTime lastVisitAt) implements AgentPublishVo {
    }
}
