package com.wenqu.ai.schedule;

import com.wenqu.ai.agentx.JournalRotation;
import com.wenqu.ai.agentx.SessionLogArchive;
import com.wenqu.ai.service.ArtifactService;
import com.wenqu.ai.service.AuditService;
import com.wenqu.ai.service.ChatUploadService;
import com.wenqu.ai.service.MarketService;
import com.wenqu.ai.service.NotificationService;
import com.wenqu.ai.service.OpsCheckupService;
import com.wenqu.ai.service.SandboxService;
import com.wenqu.ai.service.ScheduledJobService;
import com.wenqu.ai.service.SessionEventService;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.service.ToolSpillService;
import com.wenqu.ai.service.UserImageService;
import com.wenqu.ai.service.WorkflowService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 清理/回收/合规类周期任务依赖的服务集合。
 */
@Component
@RequiredArgsConstructor
class ScheduleCleanupDeps {

    final UserImageService userImageService;
    final ChatUploadService chatUploadService;
    final ToolSpillService toolSpillService;
    final SandboxService sandboxService;
    final SessionService sessionService;
    final SessionEventService sessionEventService;
    final NotificationService notificationService;
    final WorkflowService workflowService;
    final OpsCheckupService opsCheckupService;
    final ScheduledJobService scheduledJobService;
    final ArtifactService artifactService;
    final SessionLogArchive sessionLogArchive;
    final JournalRotation journalRotation;
    final AuditService auditService;
    final MarketService marketService;
}
