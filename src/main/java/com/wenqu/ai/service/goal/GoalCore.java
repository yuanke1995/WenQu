package com.wenqu.ai.service.goal;

import com.wenqu.ai.agent.goal.GoalPromptBuilder;
import com.wenqu.ai.agent.goal.GoalSettings;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.service.chat.ChatRunBus;
import com.wenqu.ai.service.session.SessionEventService;
import com.wenqu.ai.service.session.SessionService;

/**
 * Goal 运行时协作者的装配中心（从 {@link GoalService} 抽出）。
 *
 * <p>只做构造与依赖接线，不含业务逻辑，使 {@link GoalService} 的构造器依赖面收敛。
 */
final class GoalCore {

    private final GoalStateRuntime state;
    private final GoalQueryRuntime query;
    private final GoalCommandRuntime commands;
    private final GoalToolRuntime tools;
    private final GoalLeaseRuntime lease;
    private final GoalLaunchRuntime launch;
    private final GoalRoundLifecycle lifecycle;

    GoalCore(GoalMapper goalMapper, GoalRoundMapper roundMapper,
             SessionEventService sessionEventService, ChatRunBus chatRunBus,
             SessionService sessionService, GoalSettings settings, GoalPromptBuilder promptBuilder,
             GoalViewAssembler viewAssembler, GoalTerminalWriter terminalWriter,
             GoalAbortGuard abortGuard, GoalRoundSettler settler, GoalLeaseReclaimer reclaimer,
             GoalRoundLauncher launcher) {
        this.state = new GoalStateRuntime(goalMapper, viewAssembler, sessionEventService, chatRunBus);
        this.query = new GoalQueryRuntime(goalMapper, viewAssembler, sessionEventService, promptBuilder);
        this.lifecycle = new GoalRoundLifecycle(goalMapper, roundMapper, settler, terminalWriter,
                abortGuard, state, query);
        this.commands = new GoalCommandRuntime(goalMapper, roundMapper, sessionService, abortGuard,
                terminalWriter, settings, state, query);
        this.tools = new GoalToolRuntime(goalMapper, roundMapper, sessionEventService, state, query);
        this.lease = new GoalLeaseRuntime(reclaimer, state, query);
        this.launch = new GoalLaunchRuntime(goalMapper, roundMapper, settings, launcher, state,
                query, lifecycle);
    }

    GoalStateRuntime state() {
        return state;
    }

    GoalQueryRuntime query() {
        return query;
    }

    GoalCommandRuntime commands() {
        return commands;
    }

    GoalToolRuntime tools() {
        return tools;
    }

    GoalLeaseRuntime lease() {
        return lease;
    }

    GoalLaunchRuntime launch() {
        return launch;
    }

    GoalRoundLifecycle lifecycle() {
        return lifecycle;
    }
}
