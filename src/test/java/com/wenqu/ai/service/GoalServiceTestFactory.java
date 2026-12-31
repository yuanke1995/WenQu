package com.wenqu.ai.service;

import org.mybatis.spring.SqlSessionTemplate;
import static org.mockito.Mockito.mock;
import com.wenqu.ai.agent.goal.GoalPromptBuilder;
import com.wenqu.ai.agent.goal.GoalVerifier;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.service.agents.ArtifactService;
import com.wenqu.ai.run.RunLiveEventPublisher;
import com.wenqu.ai.service.chat.SessionLiveHub;
import com.wenqu.ai.service.goal.GoalRoundSettler;
import com.wenqu.ai.service.goal.GoalService;
import com.wenqu.ai.service.session.SessionEventService;
import com.wenqu.ai.service.session.SessionService;

/** 目标服务完整装配（含结算器），供本地集成测试复用。 */
final class GoalServiceTestFactory {

    private GoalServiceTestFactory() {
    }

    static GoalService newService(SqlSessionTemplate template, GoalMapper goalMapper,
                                  GoalRoundMapper roundMapper, SessionService sessionService) {
        GoalServiceTestParts.Parts parts = GoalServiceTestParts.create(template, goalMapper, roundMapper);
        GoalRoundSettler settler = new GoalRoundSettler(goalMapper, roundMapper,
                mock(GoalVerifier.class), parts.settings(), mock(ArtifactService.class),
                parts.terminalWriter());
        return new GoalService(
                goalMapper, roundMapper,
                mock(SessionEventService.class), mock(RunLiveEventPublisher.class), sessionService,
                mock(ArtifactService.class), parts.settings(), mock(GoalPromptBuilder.class),
                parts.viewAssembler(), parts.terminalWriter(), parts.abortGuard(),
                settler, parts.reclaimer(), parts.launcher(), mock(SessionLiveHub.class));
    }
}
