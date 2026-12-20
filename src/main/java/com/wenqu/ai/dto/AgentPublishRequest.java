package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

import java.util.List;

/** 智能体公开分享发布/更新请求。 */
@Data
@Schema(description = "智能体公开分享发布/更新请求")
public class AgentPublishRequest {
    @Schema(description = "是否启用公开分享")
    private Object enabled;
    @Schema(description = "是否开放 MCP 端点（须先启用分享）")
    private Object mcpEnabled;
    @Schema(description = "游客是否可用图片理解")
    private Object guestImages;
    @Schema(description = "游客是否可上传文件")
    private Object guestFiles;
    @Schema(description = "游客对话使用的模型引用（空=跟随智能体）")
    private Object modelRef;
    @Schema(description = "游客可用的 MCP 服务名清单（须是本人已登记的）")
    private List<Object> guestMcpServers;
    @Schema(description = "是否开放变量传递")
    private Object variables;
}
