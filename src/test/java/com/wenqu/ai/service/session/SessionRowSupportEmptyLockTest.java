package com.wenqu.ai.service.session;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.util.RedisUtil;

class SessionRowSupportEmptyLockTest {

    private final RedisUtil redisUtil = mock(RedisUtil.class);
    private final SessionMapper sessionMapper = mock(SessionMapper.class);
    private final MessageMapper messageMapper = mock(MessageMapper.class);
    private final ModelRegistryService modelRegistryService = mock(ModelRegistryService.class);
    private final WorkspaceService projectService = mock(WorkspaceService.class);
    private final SessionRowSupport support = new SessionRowSupport(redisUtil, sessionMapper,
            messageMapper, modelRegistryService, projectService);

    @Test
    void reusesEmptyLockWithOwnerTokenAndReleasesByOwner() {
        String lockKey = SessionCacheKeys.PREFIX + "empty-lock:u1";
        when(projectService.ensureConversationWorkspace("u1")).thenReturn(null);
        when(redisUtil.setStringIfAbsent(eq(lockKey), anyString(), any(Duration.class))).thenReturn(true);
        when(sessionMapper.selectList(any())).thenReturn(List.of());

        support.createOrReuseEmptySession("u1", null);

        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(redisUtil).setStringIfAbsent(eq(lockKey), token.capture(), any(Duration.class));
        assertNotNull(token.getValue());
        verify(redisUtil).execute(any(), eq(List.of(lockKey)), eq(token.getValue()));
        ArgumentCaptor<Session> inserted = ArgumentCaptor.forClass(Session.class);
        verify(sessionMapper).insert(inserted.capture());
    }
}
