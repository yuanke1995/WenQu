package com.wenqu.ai.agent.slash;

/**
 * 斜杠命令执行上下文：身份与会话由 HTTP 入口装配，handler 不读请求静态状态。
 *
 * @param uid       当前登录用户
 * @param sessionId 当前会话 id（可空；requiresSession 命令由服务层先校验非空）
 * @author yuanke
 */
public record SlashCommandContext(String uid, String sessionId) {
}
