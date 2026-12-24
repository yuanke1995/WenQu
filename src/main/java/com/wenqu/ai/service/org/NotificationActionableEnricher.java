package com.wenqu.ai.service.org;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.NotificationMapper;
import com.wenqu.ai.mapper.TenantRequestMapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.TenantRequest;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.service.config.ConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 待处理类通知的实时状态补全与自动归档：查底层表状态并回落 actionable/已读。
 *
 * <p>从 {@link NotificationService} 拆出，列表与未读数轮询共用同一口径。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationActionableEnricher {

    /** 待处理类通知：底层记录裁决后自动收敛为已读的类型 */
    private static final List<String> PENDING_AUTO_READ_TYPES = List.of(
            Notification.TYPE_TOOL_APPROVAL, Notification.TYPE_TOOL_ASK, Notification.TYPE_PLAN_APPROVAL,
            Notification.TYPE_WORKFLOW_APPROVAL, Notification.TYPE_TENANT_REQUEST);

    private final NotificationMapper notificationMapper;
    /** 判定「待处理」是否还真的待处理：审批 / 工作流运行 / 租户申请三张底层表的实时状态 */
    private final ToolApprovalMapper toolApprovalMapper;
    private final WorkflowRunMapper workflowRunMapper;
    private final TenantRequestMapper tenantRequestMapper;
    private final ConfigService configService;

    private static final String TOOL_ASK = "askUser";
    private static final String TOOL_PLAN = "planApproval";

    /** 待处理条目需要查询的三类底层记录 id。 */
    private record PendingIds(Set<String> toolIds, Set<String> runIds, Set<String> requestIds) {
    }

    /**
     * 给「待处理」类条目补 actionable：查底层表的实时状态。
     * <p>记录已不存在（过保留期/被清理）也按已处理处理，避免一直挂着「去处理」——
     * 这类历史行不需要回填，列表返回时自动纠正。
     * <p>只有本页最多 50 条，按三类各做一次 selectBatchIds，不做逐条 N+1。
     */
    void enrich(List<Notification> rows) {
        if (rows == null || rows.isEmpty()){ return; }
        PendingIds ids = collectIds(rows);
        Set<String> activeTools = loadActiveTools(ids.toolIds());
        Map<String, String> runStatus = loadRunStatus(ids.runIds());
        Map<String, String> requestStatus = loadRequestStatus(ids.requestIds());
        List<String> autoReadIds = new ArrayList<>();
        for (Notification n : rows) {
            if (n == null){ continue; }
            applyActionable(n, activeTools, runStatus, requestStatus, autoReadIds);
        }
        flushAutoRead(autoReadIds);
    }

    private static PendingIds collectIds(List<Notification> rows) {
        Set<String> toolIds = new HashSet<>();
        Set<String> runIds = new HashSet<>();
        Set<String> requestIds = new HashSet<>();
        for (Notification n : rows) {
            if (n == null){ continue; }
            String type = n.getType();
            if (isToolApprovalType(type)) {
                if (n.getRefSub() != null && !n.getRefSub().isBlank()){ toolIds.add(n.getRefSub()); }
            } else if (Notification.TYPE_WORKFLOW_APPROVAL.equals(type)) {
                if (n.getRefSub() != null && !n.getRefSub().isBlank()){ runIds.add(n.getRefSub()); }
            } else if (Notification.TYPE_TENANT_REQUEST.equals(type)) {
                if (n.getRefId() != null && !n.getRefId().isBlank()){ requestIds.add(n.getRefId()); }
            }
        }
        return new PendingIds(toolIds, runIds, requestIds);
    }

    private static boolean isToolApprovalType(String type) {
        return Notification.TYPE_TOOL_APPROVAL.equals(type)
                || Notification.TYPE_TOOL_ASK.equals(type)
                || Notification.TYPE_PLAN_APPROVAL.equals(type);
    }

    /**
     * 底层仍是 PENDING 且仍在等待窗口内的审批。
     * <p>窗口过期后本轮已不再接受批准（pending 查询也不返回它），但数据库状态要等本轮收口才会落
     * STOPPED/TIMEOUT；这段时间通知若只看 status 会继续显示「去处理」，点进去只会得到「已超时或已失效」。
     */
    private Set<String> loadActiveTools(Set<String> ids) {
        Set<String> active = new HashSet<>();
        if (ids.isEmpty()){ return active; }
        long now = System.currentTimeMillis();
        for (ToolApproval t : toolApprovalMapper.selectBatchIds(ids)) {
            if (t == null || !"PENDING".equals(t.getStatus())){ continue; }
            if (approvalWithinWindow(t, now)){ active.add(t.getId()); }
        }
        return active;
    }

    private boolean approvalWithinWindow(ToolApproval t, long now) {
        if (t.getCreatedAt() == null){ return true; }
        long created = t.getCreatedAt().atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        if (created <= 0L){ return true; }
        return created + approvalWindowOf(t.getToolName()) > now;
    }

    private long approvalWindowOf(String toolName) {
        String key = "chat.approvalTimeoutMs";
        if (TOOL_ASK.equals(toolName)){ key = "chat.askTimeoutMs"; }
        else if (TOOL_PLAN.equals(toolName)){ key = "chat.planTimeoutMs"; }
        long t = configService.getLong(key);
        if (t > 0L){ return t; }
        return "chat.approvalTimeoutMs".equals(key) ? 120000L : 600000L;
    }

    private Map<String, String> loadRunStatus(Set<String> ids) {
        Map<String, String> status = new HashMap<>();
        if (!ids.isEmpty()) {
            for (WorkflowRun r : workflowRunMapper.selectBatchIds(ids)) {
                if (r != null){ status.put(r.getId(), r.getStatus()); }
            }
        }
        return status;
    }

    private Map<String, String> loadRequestStatus(Set<String> ids) {
        Map<String, String> status = new HashMap<>();
        if (!ids.isEmpty()) {
            for (TenantRequest t : tenantRequestMapper.selectBatchIds(ids)) {
                if (t != null){ status.put(t.getId(), t.getStatus()); }
            }
        }
        return status;
    }

    private static void applyActionable(Notification n, Set<String> activeTools,
                                        Map<String, String> runStatus, Map<String, String> requestStatus,
                                        List<String> autoReadIds) {
        String type = n.getType();
        boolean resolvedAction = false;
        if (isToolApprovalType(type)) {
            // 找不到记录 = 已被清理/不存在，同样不再让人「去处理」；过期但尚未收口的也不算了
            boolean act = activeTools.contains(n.getRefSub());
            n.setActionable(act);
            resolvedAction = !act;
        } else if (Notification.TYPE_WORKFLOW_APPROVAL.equals(type)) {
            boolean act = "waiting_approval".equals(runStatus.get(n.getRefSub()));
            n.setActionable(act);
            resolvedAction = !act;
        } else if (Notification.TYPE_TENANT_REQUEST.equals(type)) {
            boolean act = "pending".equals(requestStatus.get(n.getRefId()));
            n.setActionable(act);
            resolvedAction = !act;
        } else if (Notification.TYPE_MODEL_QUOTA.equals(type)) {
            // 额度类没有可查的「已处理」表：保留到用户手动清理
            n.setActionable(true);
        }
        // 已经处理完的待办不再需要「未读」提醒：顺手置已读，未读角标与待处理桶一起收敛
        if (resolvedAction && (n.getReadFlag() == null || n.getReadFlag() == 0)) {
            n.setReadFlag(1);
            n.setReadTime(LocalDateTime.now());
            autoReadIds.add(n.getId());
        }
    }

    private void flushAutoRead(List<String> autoReadIds) {
        if (autoReadIds.isEmpty()) {
            return;
        }
        try {
            notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                    .in(Notification::getId, autoReadIds)
                    .eq(Notification::getReadFlag, 0)
                    .set(Notification::getReadFlag, 1)
                    .set(Notification::getReadTime, LocalDateTime.now()));
        } catch (Exception e) {
            // 自动归档失败不影响列表本身：本次返回仍按已处理展示，下次再试
            log.warn("[NOTIFY] 已处理通知自动置已读失败 count={}: {}", autoReadIds.size(), e.getMessage());
        }
    }

    /**
     * 把「底层已处理但仍未读」的待办通知置已读（与列表的 {@link #enrich} 同一口径）。
     * <p>未读数轮询必须先过这一道：否则批准/答复/驳回之后，红标要等用户点开通知列表才消失——
     * 角标与待处理状态各说各话，就是「通知红标不联动」的报法。待处理未读通常只有几条，代价可控。
     */
    void autoReadResolvedPending(String uid) {
        try {
            List<Notification> rows = notificationMapper.selectList(new LambdaQueryWrapper<Notification>()
                    .eq(Notification::getUid, uid)
                    .eq(Notification::getReadFlag, 0)
                    .in(Notification::getType, PENDING_AUTO_READ_TYPES));
            if (!rows.isEmpty()){ enrich(rows); }
        } catch (Exception e) {
            // 收敛失败不影响计数本身：本次按原样返回，下次轮询再试
            log.warn("[NOTIFY] 待处理通知自动收敛失败 uid={}: {}", uid, e.getMessage());
        }
    }
}
