package com.wenqu.ai.service.workflow;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.WorkflowRun;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/**
 * 运行记录读取与进度流订阅（从 {@link WorkflowService} 抽出）：
 * 读取权校验后查最近记录 / 单条 trace / 订阅 SSE 进度流。
 */
@Component
final class WorkflowRunReadService {

    private final WorkflowQueryFacade queryFacade;
    private final WorkflowRunMapper runMapper;
    private final WorkflowRunStreamService stream;

    WorkflowRunReadService(WorkflowQueryFacade queryFacade, WorkflowRunMapper runMapper,
                           WorkflowRunStreamService stream) {
        this.queryFacade = queryFacade;
        this.runMapper = runMapper;
        this.stream = stream;
    }

    /** 某工作流的运行记录（最近 50 条，新→旧）：读取权校验后按 started_at 倒序（共享只读者可见） */
    List<WorkflowRun> listRuns(String workflowId) {
        queryFacade.requireRead(workflowId);
        return runMapper.selectList(new LambdaQueryWrapper<WorkflowRun>()
                .eq(WorkflowRun::getWorkflowId, workflowId)
                .orderByDesc(WorkflowRun::getStartedAt)
                .last("LIMIT 50"));
    }

    /** 单条运行记录（含完整 trace）：读取权校验 + run 归属该工作流（共享只读者可见） */
    WorkflowRun getRun(String workflowId, String runId) {
        queryFacade.requireRead(workflowId);
        WorkflowRun r = runMapper.selectById(runId);
        if (r == null || !workflowId.equals(r.getWorkflowId())) {
            throw new BizException(404, "运行记录不存在");
        }
        return r;
    }

    /**
     * 订阅某次运行的进度流：读取权校验后，按 run 快照（当前状态 + 已产生 trace）订阅——
     * 订阅前完成的节点由快照回放补齐，已终态则回放后立即关闭（断线重连 / 迟到订阅都不丢时间线）。
     */
    SseEmitter subscribeRunStream(String workflowId, String runId) {
        WorkflowRun run = getRun(workflowId, runId);
        return stream.subscribe(runId, run.getStatus(), WorkflowDslCodecs.parseTraceList(run.getNodeTraces()));
    }
}
