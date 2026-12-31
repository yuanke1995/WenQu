package com.wenqu.ai.service.workflow;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.quota.QuotaCounterService;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.vo.workflow.WorkflowAutomationVo;
import com.wenqu.ai.vo.workflow.WorkflowEventTriggerVo;

/**
 * 触发与自动化门面（从 {@link WorkflowService} 抽出）：
 * 包装 {@link WorkflowTriggerService}、{@link WorkflowAutomationService}、{@link WorkflowApprovalReaper}
 * 及其宿主出口。
 */
@Component
final class WorkflowTriggerFacade {

    /** 支持的事件类型注册表（第 4 期首源；新增源在此登记并由 WorkflowEventTriggerService 接线） */
    static final Set<String> EVENT_TYPES = WorkflowAutomationService.EVENT_TYPES;

    private final WorkflowTriggerService triggerService;
    private final WorkflowTriggerHost triggerHost;
    private final WorkflowAutomationService automationService;
    private final WorkflowApprovalReaper reaper;

    WorkflowTriggerFacade(WorkflowMapper workflowMapper, WorkflowRunMapper runMapper,
                          WorkspaceService projectService, ToolApprovalMapper toolApprovalMapper,
                          WorkflowTriggerHost triggerHost, QuotaCounterService quotaCounters) {
        this.triggerService = new WorkflowTriggerService(workflowMapper, runMapper, projectService, quotaCounters);
        this.triggerHost = triggerHost;
        this.automationService = new WorkflowAutomationService(workflowMapper);
        this.reaper = new WorkflowApprovalReaper(runMapper, toolApprovalMapper, quotaCounters);
    }

    /** 保存自动化配置（定时 + 回调 + webhook + 事件），仅管理权可改。 */
    WorkflowAutomationVo saveAutomation(String id, Map<String, Object> body) {
        return automationService.save(triggerHost.requireManage(id), body);
    }

    /** 自动化配置（含回调地址，读取同样要管理权）。 */
    WorkflowAutomationVo automationConfig(String id) {
        triggerHost.requireManage(id);
        return automationService.config(id);
    }

    /** 解析 event_triggers JSON 列（坏数据按未订阅处理）。 */
    static List<WorkflowEventTriggerVo> parseEventTriggers(String json) {
        return WorkflowAutomationService.parseEventTriggers(json);
    }

    /** 定时触发扫描（ScheduleCenter 周期调用；守卫口径见 {@link WorkflowTriggerService#tickSchedules}）。 */
    int tickSchedules() {
        return triggerService.tickSchedules(triggerHost);
    }

    /** 手动立即触发一次定时运行（管理权）：同步返回终态 run。 */
    WorkflowRun runScheduleNow(String id) {
        return triggerService.runScheduleNow(triggerHost, id);
    }

    /** Webhook 入站触发（令牌即凭证，语义见 {@link WorkflowTriggerService#runByWebhook}）。 */
    WorkflowRun runByWebhook(String token, Map<String, Object> inputs) {
        return triggerService.runByWebhook(triggerHost, token, inputs);
    }

    /** 事件触发运行（由 WorkflowEventTriggerService 派发）。 */
    WorkflowRun runByEvent(String workflowId, Map<String, Object> inputs) {
        return triggerService.runByEvent(triggerHost, workflowId, inputs);
    }

    /** 挂起审批的孤儿记录回收（ScheduleCenter 周期调用，语义见 {@link WorkflowApprovalReaper#reapOrphans}）。 */
    int reapApprovalOrphans() {
        return reaper.reapOrphans();
    }

    /** 运行记录超期物理清理（挂起审批的 run 不删）。 */
    int cleanupExpiredRuns(int retentionDays) {
        return reaper.cleanupExpired(retentionDays);
    }
}
