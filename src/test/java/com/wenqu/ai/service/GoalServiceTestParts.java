package com.wenqu.ai.service;

import org.mybatis.spring.SqlSessionTemplate;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.wenqu.ai.agent.goal.GoalPromptBuilder;
import com.wenqu.ai.agent.goal.GoalSettings;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.mapper.GoalEvidenceMapper;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.service.chat.SteerQueueService;
import com.wenqu.ai.service.chat.TurnNotifyService;
import com.wenqu.ai.service.goal.GoalAbortGuard;
import com.wenqu.ai.service.goal.GoalLeaseReclaimer;
import com.wenqu.ai.service.goal.GoalRoundLauncher;
import com.wenqu.ai.service.goal.GoalTerminalWriter;
import com.wenqu.ai.service.goal.GoalViewAssembler;
import com.wenqu.ai.service.session.SessionEventService;

/** 目标服务协作方的测试装配。 */
final class GoalServiceTestParts {

    record Parts(GoalSettings settings, GoalTerminalWriter terminalWriter,
                 GoalViewAssembler viewAssembler, GoalAbortGuard abortGuard,
                 GoalLeaseReclaimer reclaimer, GoalRoundLauncher launcher) {
    }

    private GoalServiceTestParts() {
    }

    static Parts create(SqlSessionTemplate template, GoalMapper goalMapper, GoalRoundMapper roundMapper) {
        GoalSettings settings = mock(GoalSettings.class);
        when(settings.heartbeatStaleSeconds()).thenReturn(90);
        when(settings.staleGraceSeconds()).thenReturn(90);
        when(settings.nextRoundDelaySeconds()).thenReturn(2);
        GoalTerminalWriter terminalWriter = new GoalTerminalWriter(goalMapper, roundMapper,
                mock(SessionEventService.class), mock(TurnNotifyService.class),
                mock(SteerQueueService.class), settings);
        GoalViewAssembler viewAssembler = new GoalViewAssembler(goalMapper,
                template.getMapper(GoalEvidenceMapper.class), settings,
                mock(FrameworkSessions.class));
        GoalAbortGuard abortGuard = new GoalAbortGuard(goalMapper, roundMapper,
                mock(FrameworkSessions.class));
        GoalLeaseReclaimer reclaimer = new GoalLeaseReclaimer(goalMapper, roundMapper, settings);
        GoalRoundLauncher launcher = new GoalRoundLauncher(goalMapper, roundMapper,
                mock(GoalPromptBuilder.class), settings);
        return new Parts(settings, terminalWriter, viewAssembler, abortGuard, reclaimer, launcher);
    }
}
