package com.wenqu.ai.service.document;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.mapper.DocIndexedOutboxMapper;
import com.wenqu.ai.model.DocIndexedOutbox;

class DocIndexedOutboxServiceTest {

    private final DocIndexedOutboxMapper mapper = mock(DocIndexedOutboxMapper.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final DocIndexedOutboxService service = new DocIndexedOutboxService(mapper, publisher);

    @Test
    void recordInsertsPendingRow() {
        service.record("d1", "kb1", "a.md", "u1");
        ArgumentCaptor<DocIndexedOutbox> cap = ArgumentCaptor.forClass(DocIndexedOutbox.class);
        verify(mapper).insert(cap.capture());
        assertEquals("pending", cap.getValue().getStatus());
        assertEquals(0, cap.getValue().getAttempts());
        assertEquals("d1", cap.getValue().getDocId());
    }

    @Test
    void dispatchPublishesAndMarksDone() {
        DocIndexedOutbox row = row("r1", 0);
        when(mapper.selectDue(50)).thenReturn(List.of(row));
        assertEquals(1, service.dispatchDue());
        verify(publisher).publishEvent(any(DocIndexedEvent.class));
        assertEquals("done", row.getStatus());
        verify(mapper).updateById(row);
    }

    @Test
    void dispatchFailureSchedulesRetry() {
        DocIndexedOutbox row = row("r2", 1);
        when(mapper.selectDue(50)).thenReturn(List.of(row));
        doThrow(new RuntimeException("boom")).when(publisher).publishEvent(any(Object.class));
        assertEquals(0, service.dispatchDue());
        assertEquals("pending", row.getStatus());
        assertEquals(2, row.getAttempts());
        assertTrue(row.getNextRetryAt().isAfter(LocalDateTime.now()));
        verify(mapper).updateById(row);
    }

    private static DocIndexedOutbox row(String id, int attempts) {
        DocIndexedOutbox r = new DocIndexedOutbox();
        r.setId(id);
        r.setDocId("d1");
        r.setKbId("kb1");
        r.setDocTitle("a.md");
        r.setUid("u1");
        r.setStatus("pending");
        r.setAttempts(attempts);
        r.setNextRetryAt(LocalDateTime.now().minusSeconds(1));
        return r;
    }
}
