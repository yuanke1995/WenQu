package com.wenqu.ai.service.session;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Session;

/** 团队开关来源：显式开启展示输入框团队 chip，聊天意图门静默开启不展示。 */
class SessionTeamServiceTest {

    @Test
    @DisplayName("静默开启写 team_chip=0，读回不展示 chip；显式开启写 1 且展示")
    void teamChipSource() {
        SessionMapper mapper = mock(SessionMapper.class);
        SessionTeamService service = new SessionTeamService(mapper, mock(MessageMapper.class));

        service.setTeamEnabled("s1", true, false);
        ArgumentCaptor<Session> cap = ArgumentCaptor.forClass(Session.class);
        verify(mapper).updateById(cap.capture());
        assertEquals(1, cap.getValue().getTeamEnabled());
        assertEquals(0, cap.getValue().getTeamChip());

        Session row = new Session();
        row.setTeamEnabled(1);
        row.setTeamChip(0);
        when(mapper.selectById("s1")).thenReturn(row);
        assertTrue(service.isTeamEnabled("s1"));
        assertFalse(service.isTeamChipVisible("s1"));

        service.setTeamEnabled("s1", true);
        verify(mapper, times(2)).updateById(cap.capture());
        assertEquals(1, cap.getValue().getTeamChip());
        row.setTeamChip(1);
        assertTrue(service.isTeamChipVisible("s1"));
    }
}
