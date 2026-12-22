package com.wenqu.ai.agentx;

import org.springframework.stereotype.Component;

/**
 * 框架引擎聊天轮核心：图片落盘、问题前置、槽位绑定、会话打开、暖场闸归零、轮上下文、提交、开场与失败出口。
 * <p>从 {@code AgentscopeChatEngine} 构造器拆出，收敛单类耦合。
 */
@Component
public class AgentxEngineCoreChat {

    private final AgentxImageIntake imageIntake;
    private final AgentxTurnPrelude turnPrelude;
    private final AgentxTurnSlotBinder slotBinder;
    private final AgentxSessionOpener sessionOpener;
    private final AgentxSessionWarmup sessionWarmup;
    private final AgentxTurnGateReset gateReset;
    private final AgentxPermissionContextSync permissionContextSync;
    private final AgentxTurnInput turnInput;
    private final AgentxTurnContext turnContext;
    private final AgentxTurnSubmit turnSubmit;
    private final AgentxChatPrologue chatPrologue;
    private final AgentxFailLoud failLoudHandler;

    public AgentxEngineCoreChat(AgentxEngineDepsA depsA, AgentxEngineDepsB depsB, AgentxEngineDepsC depsC,
                                AgentxEngineCoreShared shared, AgentxEngineCoreModel modelCore,
                                AgentxTurnDefaults defaults, AgentxEngineState state) {
        this.imageIntake = new AgentxImageIntake(depsA.modelRegistry(), depsA.userImages());
        this.turnPrelude = new AgentxTurnPrelude(depsA.tools(), depsC.goalService(), modelCore.turnSupport());
        this.slotBinder = new AgentxTurnSlotBinder(depsA.tools(), depsA.sessions(), depsB.turnChangeService());
        this.sessionOpener = new AgentxSessionOpener(depsA.sessions(), depsA.tools(), depsA.sandboxService(),
                shared.sandboxIntent(), shared.agentBinding());
        this.sessionWarmup = new AgentxSessionWarmup(depsC.journalRotation(), shared.sessionGateway());
        this.gateReset = new AgentxTurnGateReset(depsA.sessions());
        this.permissionContextSync = new AgentxPermissionContextSync(depsA.sessions());
        this.turnInput = new AgentxTurnInput(depsC.goalService(), modelCore.promptAssembler(),
                c -> depsA.tools().agentMentionDirective(c, depsA.tools().policyFor(c)));
        this.turnContext = new AgentxTurnContext(modelCore.recordingFactory(), turnInput, depsA.sessions(),
                depsA.tools(), gateReset, sessionWarmup);
        this.turnSubmit = new AgentxTurnSubmit(depsA.sessions(), depsA.tools());
        this.chatPrologue = new AgentxChatPrologue(depsA.modelRegistry(), depsA.tools(), depsC.goalService(),
                state.backgroundGoalTurns(), depsC.chatService()::resolveTurnModel,
                defaults::isTeamMemberSession, state::memberLiveFeed);
        this.failLoudHandler = new AgentxFailLoud(depsA.tools(), modelCore.turnSupport(), depsA.userImages(),
                depsC.turnNotify(), depsC.agentWebhookService(), defaults::turnIdOf);
    }

    AgentxImageIntake imageIntake() { return imageIntake; }

    AgentxTurnPrelude turnPrelude() { return turnPrelude; }

    AgentxTurnSlotBinder slotBinder() { return slotBinder; }

    AgentxSessionOpener sessionOpener() { return sessionOpener; }

    AgentxTurnContext turnContext() { return turnContext; }

    AgentxPermissionContextSync permissionContextSync() { return permissionContextSync; }

    AgentxTurnSubmit turnSubmit() { return turnSubmit; }

    AgentxChatPrologue chatPrologue() { return chatPrologue; }

    AgentxFailLoud failLoudHandler() { return failLoudHandler; }
}
