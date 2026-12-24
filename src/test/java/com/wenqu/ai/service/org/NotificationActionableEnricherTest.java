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
import com.wenqu.ai.service.config.ConfigService;

/** 待处理通知的实时状态补全：超时窗口已过的审批不能再显示「去处理」。 */
class NotificationActionableEnricherTest {

    private static final long APPROVAL_WINDOW = 300_000L;

    private final NotificationMapper notificationMapper = mock(NotificationMapper.class);
    private final ToolApprovalMapper toolApprovalMapper = mock(ToolApprovalMapper.class);
    private final ConfigService configService = mock(ConfigService.class);

    private NotificationActionableEnricher enricher() {
        when(configService.getLong("chat.approvalTimeoutMs")).thenReturn(APPROVAL_WINDOW);
        when(configService.getLong("chat.askTimeoutMs")).thenReturn(600_000L);
        when(configService.getLong("chat.planTimeoutMs")).thenReturn(600_000L);
        return new NotificationActionableEnricher(notificationMapper, toolApprovalMapper,
                mock(WorkflowRunMapper.class), mock(TenantRequestMapper.class), configService);
    }

    @Test
    @DisplayName("审批仍在窗口内：通知可处理")
    void pendingApprovalWithinWindowIsActionable() {
        Notification n = toolApprovalNotification("a-fresh");
        ToolApproval a = approval("a-fresh", "PENDING", LocalDateTime.now());
        when(toolApprovalMapper.selectBatchIds(anyCollection())).thenReturn(List.of(a));

        enricher().enrich(List.of(n));

        assertThat(n.getActionable()).isTrue();
        assertThat(n.getReadFlag()).isZero();
    }

    @Test
    @DisplayName("审批已过等待窗口但状态仍是 PENDING：通知也不能再给「去处理」")
    void expiredPendingApprovalIsNotActionable() {
        Notification n = toolApprovalNotification("a-expired");
        ToolApproval a = approval("a-expired", "PENDING",
                LocalDateTime.now().minusSeconds(APPROVAL_WINDOW / 1000 + 60));
        when(toolApprovalMapper.selectBatchIds(anyCollection())).thenReturn(List.of(a));

        enricher().enrich(List.of(n));

        assertThat(n.getActionable()).isFalse();
        assertThat(n.getReadFlag()).isEqualTo(1);
        assertThat(n.getReadTime()).isNotNull();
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
    @DisplayName("askUser 提问卡沿用自己更长的等待窗口（不是审批的 5 分钟）")
    void askUsesItsOwnLongerWindow() {
        Notification n = notification(Notification.TYPE_TOOL_ASK, "a-ask");
        ToolApproval a = approval("a-ask", "PENDING", LocalDateTime.now().minusMinutes(8));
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
