package com.wenqu.ai.schedule;

import org.springframework.stereotype.Component;
import com.wenqu.ai.service.ops.DashboardService;
import com.wenqu.ai.service.document.DocIndexedOutboxService;
import com.wenqu.ai.service.document.DocumentService;
import com.wenqu.ai.service.document.ParseQueueService;
import com.wenqu.ai.service.eval.RetrievalEvalGovernanceService;
import com.wenqu.ai.service.eval.RetrievalEvalRunService;
import com.wenqu.ai.service.ops.TraceService;
import com.wenqu.ai.service.webhook.WebhookDeliveryWorker;
import com.wenqu.ai.startup.OrphanTurnRunner;
import lombok.RequiredArgsConstructor;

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
    final DocIndexedOutboxService docIndexedOutboxService;
    final TraceService traceService;
    final OrphanTurnRunner orphanTurnRunner;
    final WebhookDeliveryWorker webhookDeliveryWorker;
    final DashboardService dashboardService;
}
