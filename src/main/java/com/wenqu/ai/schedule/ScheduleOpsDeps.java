package com.wenqu.ai.schedule;

import com.wenqu.ai.service.DashboardService;
import com.wenqu.ai.service.DocumentService;
import com.wenqu.ai.service.ParseQueueService;
import com.wenqu.ai.service.RetrievalEvalGovernanceService;
import com.wenqu.ai.service.RetrievalEvalRunService;
import com.wenqu.ai.service.TraceService;
import com.wenqu.ai.service.webhook.AgentWebhookService;
import com.wenqu.ai.startup.OrphanTurnRunner;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 巡检/评估/扫描/看板类周期任务依赖的服务集合。
 */
@Component
@RequiredArgsConstructor
class ScheduleOpsDeps {

    final RetrievalEvalRunService retrievalEvalRunService;
    final RetrievalEvalGovernanceService retrievalEvalGovernanceService;
    final DocumentService documentService;
    final ParseQueueService parseQueueService;
    final TraceService traceService;
    final OrphanTurnRunner orphanTurnRunner;
    final AgentWebhookService agentWebhookService;
    final DashboardService dashboardService;
}
