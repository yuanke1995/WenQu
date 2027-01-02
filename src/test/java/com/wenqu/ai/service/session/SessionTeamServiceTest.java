package com.wenqu.ai.service.session;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Session;

/** 团队开关：只写会话级 enabled，不再维护输入框 chip 标记。 */
class SessionTeamServiceTest {

    @Test
    @DisplayName("开启写 team_enabled=1、关闭写 0；读侧以会话行 enabled 为准")
    void teamEnabledToggle() {
        SessionMapper mapper = mock(SessionMapper.class);
        SessionTeamService service = new SessionTeamService(mapper, mock(MessageMapper.class));

        service.setTeamEnabled("s1", true);
        ArgumentCaptor<Session> cap = ArgumentCaptor.forClass(Session.class);
        verify(mapper).updateById(cap.capture());
        assertEquals(1, cap.getValue().getTeamEnabled());

        Session row = new Session();
        row.setTeamEnabled(1);
        when(mapper.selectById("s1")).thenReturn(row);
        assertTrue(service.isTeamEnabled("s1"));

        service.setTeamEnabled("s1", false);
        verify(mapper, org.mockito.Mockito.times(2)).updateById(cap.capture());
        assertEquals(0, cap.getValue().getTeamEnabled());
        row.setTeamEnabled(0);
        assertFalse(service.isTeamEnabled("s1"));
    }
}
