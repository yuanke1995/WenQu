package com.wenqu.ai.schedule;

import org.springframework.stereotype.Component;
import com.wenqu.ai.agentx.JournalRotation;
import com.wenqu.ai.agentx.SessionLogArchive;
import com.wenqu.ai.service.agents.ArtifactService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.chat.ChatUploadService;
import com.wenqu.ai.service.market.MarketService;
import com.wenqu.ai.service.org.NotificationService;
import com.wenqu.ai.service.ops.OpsCheckupService;
import com.wenqu.ai.service.sandbox.SandboxService;
import com.wenqu.ai.service.ops.ScheduledJobService;
import com.wenqu.ai.service.session.SessionArchiveService;
import com.wenqu.ai.service.session.SessionEventService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.agents.ToolSpillService;
import com.wenqu.ai.service.user.UserImageService;
import com.wenqu.ai.service.workflow.WorkflowService;
import lombok.RequiredArgsConstructor;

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
    final SessionArchiveService sessionArchiveService;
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
