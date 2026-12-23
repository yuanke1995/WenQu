package com.wenqu.ai.agent.slash;

/**
 * 斜杠命令处理器：复用现有 Service 方法执行动作，不新开信任路径。
 *
 * @author yuanke
 */
@FunctionalInterface
public interface SlashCommandHandler {

    /**
     * @param ctx  身份与会话上下文
     * @param args 命令名之后的原文（已 trim；无参数为空串）
     * @return 执行结果（失败返回 ERROR，不抛业务异常由调用方统一兜底）
     */
    SlashCommandResult handle(SlashCommandContext ctx, String args);
}
