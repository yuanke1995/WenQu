package com.wenqu.ai.agent.team;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.service.chat.TurnSource;
import com.wenqu.ai.service.session.SessionService;

/** 开轮前模式门：团队开启/计划置位、资格矩阵与失败兜底。 */
class ModeIntentServiceTest {

    private static final String UID = "u1";
    private static final String SID = "s1";

    private AgentTeamService teamService;
    private SessionService sessionService;
    private ModeIntentService service;

    @BeforeEach
    void setUp() {
        teamService = mock(AgentTeamService.class);
        sessionService = mock(SessionService.class);
        service = new ModeIntentService(teamService, sessionService);
    }

    private static ChatCommand cmd(String question) {
        return ChatCommand.builder().sessionId(SID).userId(UID).question(question).build();
    }

    @Test
    @DisplayName("团队短语：本轮开启（不展示团队 chip）并标记 teamJustEnabled")
    void teamIntentEnables() {
        when(sessionService.isTeamEnabled(SID)).thenReturn(false);
        ModeIntentService.Result r = service.applyForTurn(cmd("用团队模式解决这个问题"));
        assertTrue(r.teamJustEnabled());
        assertFalse(r.teamFailed());
        verify(teamService).setEnabled(UID, SID, true, false);
    }

    @Test
    @DisplayName("已开启不重复写；开启抛错转 teamFailed 不阻断")
    void teamAlreadyOnAndFailure() {
        when(sessionService.isTeamEnabled(SID)).thenReturn(true);
        ModeIntentService.Result on = service.applyForTurn(cmd("用团队模式解决这个问题"));
        assertFalse(on.teamJustEnabled());
        verify(teamService, never()).setEnabled(anyString(), anyString(), anyBoolean(), anyBoolean());

        when(sessionService.isTeamEnabled(SID)).thenReturn(false);
        org.mockito.Mockito.doThrow(new RuntimeException("db down"))
                .when(teamService).setEnabled(UID, SID, true, false);
        ModeIntentService.Result fail = service.applyForTurn(cmd("用团队模式解决这个问题"));
        assertTrue(fail.teamFailed());
        assertFalse(fail.teamJustEnabled());
        assertEquals(SID, fail.command().getSessionId());
    }

    @Test
    @DisplayName("计划短语：本轮命令 planMode 置 true；显式 teamMode 字段同样生效")
    void planAndExplicitFlag() {
        ModeIntentService.Result plan = service.applyForTurn(cmd("先出计划再做这个改动"));
        assertTrue(plan.command().isPlanMode());
        assertFalse(plan.teamJustEnabled());

        ChatCommand explicit = ChatCommand.builder().sessionId(SID).userId(UID)
                .question("普通问题").teamModeRequested(true).build();
        when(sessionService.isTeamEnabled(SID)).thenReturn(false);
        ModeIntentService.Result r = service.applyForTurn(explicit);
        assertTrue(r.teamJustEnabled());
        verify(teamService).setEnabled(UID, SID, true, false);
    }

    @Test
    @DisplayName("非顶层真人轮（游客/API Key/定时/子代理/成员/插话/重发）不触发")
    void eligibility() {
        ChatCommand guest = ChatCommand.builder().sessionId(SID).userId(UID)
                .question("用团队模式解决").guestMode(true).build();
        ChatCommand apiKey = ChatCommand.builder().sessionId(SID).userId(UID)
                .question("用团队模式解决").apiKey(true).build();
        ChatCommand scheduled = ChatCommand.builder().sessionId(SID).userId(UID)
                .question("用团队模式解决").source(TurnSource.SCHEDULED).build();
        ChatCommand branch = ChatCommand.builder().sessionId(SID).userId(UID)
                .question("用团队模式解决").subagentDepth(1).build();
        ChatCommand member = ChatCommand.builder().sessionId(SID).userId(UID)
                .question("用团队模式解决").memberSessionId("m1").build();
        ChatCommand steer = ChatCommand.builder().sessionId(SID).userId(UID)
                .question("用团队模式解决").fromSteer(true).build();
        ChatCommand regen = ChatCommand.builder().sessionId(SID).userId(UID)
                .question("用团队模式解决").regenerate(true).build();
        for (ChatCommand c : new ChatCommand[]{guest, apiKey, scheduled, branch, member, steer, regen}) {
            ModeIntentService.Result r = service.applyForTurn(c);
            assertFalse(r.teamJustEnabled());
            assertFalse(r.command().isPlanMode());
        }
        verify(teamService, never()).setEnabled(anyString(), anyString(), anyBoolean(), anyBoolean());
    }
}
