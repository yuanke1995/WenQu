package com.wenqu.ai.agent.slash;

/**
 * 斜杠命令注册入口：实现类自身为 Spring Bean，由 {@link SlashCommandRegistry} 构造期收集。
 *
 * @author yuanke
 */
public interface SlashCommandProvider {

    /** 本命令的完整定义。 */
    SlashCommandDefinition definition();
}
