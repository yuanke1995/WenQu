package com.wenqu.ai.service.workflow;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.RunCommand;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.run.RunCommandStore;
import lombok.RequiredArgsConstructor;

/**
 * 工作流审批的通用 Interaction 适配器：卡片归属 workflow_run，裁决写 answer 命令，
 * 调度/恢复侧通过命令收件箱消费裁决；等待本身不设超时。
 */
@Component
@RequiredArgsConstructor
public class WorkflowApprovalAdapter {

    public static final String OWNER_TYPE = "workflow_run";
    public static final String KIND = "workflow_approval";

    private final ToolApprovalMapper approvals;
    private final RunCommandStore commands;

    public record Decision(String cardId, String runId, boolean approved) {
    }

    /** CAS 卡片终态 + 写入 answer 命令（同事务）；返回裁决结果。 */
    @Transactional
    public Decision answer(String runId, boolean approved, String actorUid) {
        ToolApproval pending = approvals.firstPendingByOwner(OWNER_TYPE, runId);
        if (pending == null) {
            throw new BizException("未找到待处理的审批记录（可能已处理或已失效）");
        }
        String status = approved ? "APPROVED" : "REJECTED";
        ToolApproval cas = new ToolApproval();
        cas.setId(pending.getId());
        cas.setOwnerType(OWNER_TYPE);
        cas.setOwnerId(runId);
        cas.setStatus(status);
        if (approvals.answerPending(cas, LocalDateTime.now()) == 0) {
            throw new BizException("审批记录已被处理，请刷新后重试");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("cardId", pending.getId());
        payload.put("runId", runId);
        payload.put("approved", approved);
        RunCommand command = new RunCommand();
        command.setOwnerType(OWNER_TYPE);
        command.setOwnerId(runId);
        command.setKind(KIND);
        command.setPayloadJson(JSON.toJSONString(payload));
        command.setIdempotencyKey(pending.getId() + "|" + status);
        command.setCreatedBy(actorUid);
        commands.enqueue(command);
        return new Decision(pending.getId(), runId, approved);
    }

    /** 消费一条待处理审批命令；没有待处理命令时返回 null。 */
    @Transactional
    public Decision consume(String runId) {
        RunCommand cmd = commands.lockNextPending(OWNER_TYPE, runId);
        if (cmd == null) {
            return null;
        }
        try {
            var o = JSON.parseObject(cmd.getPayloadJson());
            Decision d = new Decision(o.getString("cardId"), runId, Boolean.TRUE.equals(o.getBoolean("approved")));
            commands.consume(cmd.getId());
            return d;
        } catch (RuntimeException e) {
            logFailure(runId, e);
            throw new BizException("审批命令载荷损坏，无法恢复运行");
        }
    }

    private static void logFailure(String runId, RuntimeException e) {
        // 保留异常给上层转业务错误，避免静默吞掉
        org.slf4j.LoggerFactory.getLogger(WorkflowApprovalAdapter.class)
                .warn("[WORKFLOW] 审批命令解析失败 run={}: {}", runId, e.toString());
    }
}
