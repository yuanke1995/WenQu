package com.wenqu.ai.service.document;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.util.RedisUtil;

class ReembedLockTest {

    private static final String KEY = DocumentService.REEMBED_LOCK_KEY;

    private final RedisUtil redisUtil = mock(RedisUtil.class);
    private final ReembedLock lock = new ReembedLock(redisUtil);

    @Test
    void acquireReturnsLeaseWhenFreeAndReleaseUsesSameToken() {
        when(redisUtil.setStringIfAbsent(eq(KEY), anyString(), any(Duration.class))).thenReturn(true);

        String token = lock.acquire();

        assertNotNull(token);
        lock.release(token);
        verify(redisUtil).execute(any(), eq(List.of(KEY)), eq(token));
    }

    @Test
    void acquireReturnsNullWhenHeldByOther() {
        when(redisUtil.setStringIfAbsent(eq(KEY), anyString(), any(Duration.class))).thenReturn(false);

        assertNull(lock.acquire());
    }

    @Test
    void acquireFailsClosedWhenRedisUnavailable() {
        when(redisUtil.setStringIfAbsent(eq(KEY), anyString(), any(Duration.class)))
                .thenThrow(new RuntimeException("redis down"));

        assertNull(lock.acquire());
    }

    @Test
    void refreshOnlySucceedsForOwner() {
        when(redisUtil.setStringIfAbsent(eq(KEY), anyString(), any(Duration.class))).thenReturn(true);
        when(redisUtil.execute(any(), eq(List.of(KEY)), any(), any())).thenReturn(1L, 0L);

        String token = lock.acquire();

        assertTrue(lock.refresh(token));
        assertFalse(lock.refresh(token));
    }
}
