package com.wenqu.ai.agentx;

import org.springframework.context.annotation.Configuration;

/**
 * 把框架引擎注册进分派工厂。
 * <p>用构造期回调而不是让 {@code ChatEngineFactory} 直接依赖本包：工厂是分派层，认不得具体引擎，
 * 否则「谁可选」这件事就得反过来改上层。注册动作本身无副作用——{@code HarnessAgent} 要到某一轮
 * 真走框架引擎时才建，注册动作本身不拉起任何框架运行时。
 * <p>构造与接线分别由 {@link AgentxEngineAssembler} 与 {@link AgentxEngineWiring} 承担。
 */
@Configuration
public class AgentxConfiguration {

    public AgentxConfiguration(AgentxEngineAssembler assembler, AgentxEngineWiring wiring) {
        AgentscopeChatEngine engine = assembler.build();
        wiring.wire(engine);
    }
}
