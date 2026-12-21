package com.wenqu.ai.agent.context;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.util.RequestUser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 内置「问渠」默认库解析失败的 fail-closed 回归：
 * 真实用户解析失败必须抛 503，不能静默回落「不限库」；系统轮没有个人默认库概念，不受影响。
 */
class RetrievalScopeFailClosedTest {

    private final KnowledgeBaseService kbService = mock(KnowledgeBaseService.class);
    private final RetrievalScopeService service = new RetrievalScopeService(kbService);

    private static Agent builtinWenqu() {
        Agent a = new Agent();
        a.setIsBuiltin(1);
        return a;
    }

    @Test
    void realUserDefaultKbFailureThrows503InsteadOfUnboundedScope() {
        when(kbService.defaultId(anyString())).thenThrow(new IllegalStateException("db down"));

        BizException ex = assertThrows(BizException.class,
                () -> service.resolve(builtinWenqu(), "real-uid", false, null));

        assertEquals(503, ex.getCode());
    }

    @Test
    void realUserBlankDefaultKbThrows503() {
        when(kbService.defaultId(anyString())).thenReturn("  ");

        BizException ex = assertThrows(BizException.class,
                () -> service.resolve(builtinWenqu(), "real-uid", false, null));

        assertEquals(503, ex.getCode());
    }

    @Test
    void systemTurnStaysUnboundedWithoutResolvingDefaultKb() {
        var scope = service.resolve(builtinWenqu(), RequestUser.SYSTEM, false, null);

        assertNull(scope.kbIds());
        verify(kbService, never()).defaultId(anyString());
    }
}
