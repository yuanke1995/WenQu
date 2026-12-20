package com.wenqu.ai.dto;

import lombok.Data;

import java.util.List;

/** 智能体公开分享发布/更新请求。 */
@Data
public class AgentPublishRequest {
    private Object enabled;
    private Object mcpEnabled;
    private Object guestImages;
    private Object guestFiles;
    private Object modelRef;
    private List<Object> guestMcpServers;
    private Object variables;
}
