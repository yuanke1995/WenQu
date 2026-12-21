package com.wenqu.ai.service.eval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AgentEvalResultMapper;
import com.wenqu.ai.mapper.AgentEvalRunMapper;
import com.wenqu.ai.model.AgentEvalResult;
import com.wenqu.ai.model.AgentEvalRun;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.agenteval.AgentEvalCancelVo;
import com.wenqu.ai.vo.agenteval.AgentEvalResultVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunDetailVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunPageVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 评测运行查询与收口：运行历史分页、单次详情、取消运行与启动残留清理。
 * 从 {@link AgentEvalService} 拆出。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class AgentEvalRunQueryService {

    private final AgentEvalRunMapper runMapper;
    private final AgentEvalResultMapper resultMapper;
    private final AgentEvalRunner runner;
    private final AgentEvalAccess access;
    private final AgentEvalCaseService caseService;

    /** 运行历史（分页，McpController 同款手工 offset 口径） */
    AgentEvalRunPageVo runsOf(String agentId, int page, int size) {
        access.mustReadable(agentId);
        long total = runMapper.selectCount(new LambdaQueryWrapper<AgentEvalRun>()
                .eq(AgentEvalRun::getAgentId, agentId));
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 100);
        List<AgentEvalRun> rows = runMapper.selectList(new LambdaQueryWrapper<AgentEvalRun>()
                .eq(AgentEvalRun::getAgentId, agentId)
                .orderByDesc(AgentEvalRun::getCreateTime)
                .last("LIMIT " + ((p - 1) * s) + "," + s));
        return new AgentEvalRunPageVo(total, p, s, rows.stream().map(AgentEvalRunVo::from).toList());
    }

    /** 单次运行详情（逐条结果 + 期望引用标题对照，供失败展开直接看「为什么」） */
    AgentEvalRunDetailVo runDetail(String runId) {
        AgentEvalRun run = runMapper.selectById(runId);
        if (run == null){ throw new BizException(404, "运行不存在"); }
        access.mustReadable(run.getAgentId());
        List<AgentEvalResult> results = resultMapper.selectList(new LambdaQueryWrapper<AgentEvalResult>()
                .eq(AgentEvalResult::getRunId, runId).orderByAsc(AgentEvalResult::getCreateTime));
        // 期望引用标题对照（失败展开卡显示「未命中」的书名而不是裸 ID）：知识块与文档分开查
        return new AgentEvalRunDetailVo(
                AgentEvalRunVo.from(run),
                results.stream().map(AgentEvalResultVo::from).toList(),
                results.size(),
                "running".equals(run.getStatus()),
                caseService.refTitlesOfAgent(run.getAgentId()));
    }

    /** 取消运行：置标记 + 叫停在跑题；运行不在本实例时把残留 running 行就地收口 */
    AgentEvalCancelVo cancelRun(String runId) {
        AgentEvalRun run = runMapper.selectById(runId);
        if (run == null){ throw new BizException(404, "运行不存在"); }
        if (!RequestUser.uid().equals(run.getCreatedBy())){ access.mustManageable(run.getAgentId()); }
        if (!"running".equals(run.getStatus())) {
            throw new BizException("该运行已结束（" + run.getStatus() + "），无需取消");
        }
        boolean active = runner.cancel(runId);
        if (!active) {
            run.setStatus("cancelled");
            run.setError("已取消：运行不在当前实例（可能刚重启），已完成结果保留");
            run.setFinishedAt(LocalDateTime.now());
            runMapper.updateById(run);
        }
        return new AgentEvalCancelVo(true, runId);
    }

    /** 重启残留：running → failed（进程没了，闸门与轮次都不在了；结果保留已完成部分） */
    int markInterruptedRuns() {
        List<AgentEvalRun> stale = runMapper.selectList(new LambdaQueryWrapper<AgentEvalRun>()
                .eq(AgentEvalRun::getStatus, "running"));
        int n = 0;
        for (AgentEvalRun r : stale) {
            r.setStatus("failed");
            r.setError("服务重启，运行中断；已完成用例结果保留");
            r.setFinishedAt(LocalDateTime.now());
            runMapper.updateById(r);
            n++;
        }
        if (n > 0){ log.warn("[AGENT-EVAL] 启动清理：{} 条残留 running 运行已置 failed", n); }
        return n;
    }
}
