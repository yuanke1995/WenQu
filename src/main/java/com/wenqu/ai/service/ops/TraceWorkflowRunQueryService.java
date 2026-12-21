package com.wenqu.ai.service.ops;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.vo.trace.TracePageVo;
import com.wenqu.ai.vo.trace.TraceRowVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 统一执行 trace 的工作流型列表查询（{@link TraceService#list} 的 workflow 分支）。
 *
 * <p>从 {@link TraceService} 拆出：按 run 分页 + 批量解析工作流名 + 转成 {@link TraceRowVo} 行。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TraceWorkflowRunQueryService {

    private final WorkflowRunMapper runMapper;
    private final WorkflowMapper workflowMapper;

    TracePageVo listWorkflowRuns(int page, int size, String keyword, Integer days) {
        LambdaQueryWrapper<WorkflowRun> qw = new LambdaQueryWrapper<WorkflowRun>();
        if (keyword != null && !keyword.isBlank()){ qw.like(WorkflowRun::getInputs, keyword.trim()); }
        if (days != null && days > 0){ qw.ge(WorkflowRun::getStartedAt, LocalDateTime.now().minusDays(days)); }
        qw.orderByDesc(WorkflowRun::getStartedAt);
        Page<WorkflowRun> pg = runMapper.selectPage(new Page<>(page, size), qw);
        Map<String, String> wfNames = new HashMap<>();
        List<TraceRowVo> rows = new ArrayList<>();
        for (WorkflowRun r : pg.getRecords()) {
            String wfName = wfNames.computeIfAbsent(r.getWorkflowId(), this::workflowName);
            rows.add(new TraceRowVo(
                    r.getId(), "workflow", r.getStartedAt(), wfName, firstInput(r.getInputs()),
                    r.getDurationMs(), null, null, null, null, null, null, null,
                    r.getStatus(), r.getTriggerType(), r.getVersion(), r.getWorkflowId()));
        }
        return new TracePageVo(rows, pg.getTotal(), page, size);
    }

    private String workflowName(String workflowId) {
        Workflow w = workflowMapper.selectById(workflowId);
        return w == null ? workflowId : w.getName();
    }

    private static String firstInput(String inputsJson) {
        try {
            Map<String, Object> m = JSON.parseObject(inputsJson == null ? "{}" : inputsJson);
            Object q = m.get("question");
            if (q == null && !m.isEmpty()){ q = m.values().iterator().next(); }
            return q == null ? "" : String.valueOf(q);
        } catch (Exception e) {
            return "";
        }
    }
}
