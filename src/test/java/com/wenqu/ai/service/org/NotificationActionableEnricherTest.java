package com.wenqu.ai.service.org;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.wenqu.ai.mapper.NotificationMapper;
import com.wenqu.ai.mapper.TenantRequestMapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.ToolApproval;

/** 待处理通知的实时状态补全：人在回路等待不设时限，只看底层是否仍是 PENDING。 */
class NotificationActionableEnricherTest {

    private final NotificationMapper notificationMapper = mock(NotificationMapper.class);
    private final ToolApprovalMapper toolApprovalMapper = mock(ToolApprovalMapper.class);

    private NotificationActionableEnricher enricher() {
        return new NotificationActionableEnricher(notificationMapper, toolApprovalMapper,
                mock(WorkflowRunMapper.class), mock(TenantRequestMapper.class));
    }

    @Test
    @DisplayName("审批仍是 PENDING：通知可处理")
    void pendingApprovalIsActionable() {
        Notification n = toolApprovalNotification("a-fresh");
        ToolApproval a = approval("a-fresh", "PENDING", LocalDateTime.now());
        when(toolApprovalMapper.selectBatchIds(anyCollection())).thenReturn(List.of(a));

        enricher().enrich(List.of(n));

        assertThat(n.getActionable()).isTrue();
        assertThat(n.getReadFlag()).isZero();
    }

    @Test
    @DisplayName("审批挂起很久仍 PENDING：等待不设时限，仍可处理")
    void longPendingApprovalIsStillActionable() {
        Notification n = toolApprovalNotification("a-old");
        ToolApproval a = approval("a-old", "PENDING", LocalDateTime.now().minusDays(2));
        when(toolApprovalMapper.selectBatchIds(anyCollection())).thenReturn(List.of(a));

        enricher().enrich(List.of(n));

        assertThat(n.getActionable()).isTrue();
        assertThat(n.getReadFlag()).isZero();
    }

    @Test
    @DisplayName("审批已是终态：通知不可处理")
    void resolvedApprovalIsNotActionable() {
        Notification n = toolApprovalNotification("a-done");
        ToolApproval a = approval("a-done", "STOPPED", LocalDateTime.now());
        when(toolApprovalMapper.selectBatchIds(anyCollection())).thenReturn(List.of(a));

        enricher().enrich(List.of(n));

        assertThat(n.getActionable()).isFalse();
    }

    @Test
    @DisplayName("askUser 提问卡同样只看 PENDING")
    void askCardPendingIsActionable() {
        Notification n = notification(Notification.TYPE_TOOL_ASK, "a-ask");
        ToolApproval a = approval("a-ask", "PENDING", LocalDateTime.now().minusHours(8));
        a.setToolName("askUser");
        when(toolApprovalMapper.selectBatchIds(anyCollection())).thenReturn(List.of(a));

        enricher().enrich(List.of(n));

        assertThat(n.getActionable()).isTrue();
    }

    private static Notification toolApprovalNotification(String refSub) {
        return notification(Notification.TYPE_TOOL_APPROVAL, refSub);
    }

    private static Notification notification(String type, String refSub) {
        Notification n = new Notification();
        n.setId("n-" + refSub);
        n.setType(type);
        n.setRefSub(refSub);
        n.setReadFlag(0);
        return n;
    }

    private static ToolApproval approval(String id, String status, LocalDateTime createdAt) {
        ToolApproval a = new ToolApproval();
        a.setId(id);
        a.setToolName("execute");
        a.setStatus(status);
        a.setCreatedAt(createdAt);
        return a;
    }
}
