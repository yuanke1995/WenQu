package com.wenqu.ai.service.eval;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.model.AgentEvalCase;
import com.wenqu.ai.model.AgentEvalRun;
import com.wenqu.ai.model.AgentEvalSuite;
import com.wenqu.ai.vo.agenteval.AgentEvalBaselineVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCancelVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCaseMutationVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCompareVo;
import com.wenqu.ai.vo.agenteval.AgentEvalGateVo;
import com.wenqu.ai.vo.agenteval.AgentEvalGenerateVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunDetailVo;
import com.wenqu.ai.vo.agenteval.AgentEvalRunPageVo;
import com.wenqu.ai.vo.agenteval.AgentEvalSummaryVo;
import com.wenqu.ai.vo.agenteval.AgentEvalSuiteDetailVo;
import lombok.RequiredArgsConstructor;

/**
 * 智能体评测编排：套件/用例 CRUD、会话采样、运行启动与闸门、门禁状态、运行对比、保存前检查。
 * <p>
 * 口径（智能体评测立项方案.md §3.2/§3.3/§6.1）：门禁状态五态
 * {@code none(无套件) / unevaluated / changed(有变更未评测) / running / pass / below}；
 * 「有变更未评测」= 当前版本号 &gt; 最近成功运行快照的版本号；归属校验：读与运行都走
 * {@link AgentService#get}（可读即可见）——评测不改智能体本身，内置「问渠」没有归属人，
 * 按 manageable 判会让所有非管理员永远跑不了它的回归；只有「保存前检查」走 manageable，
 * 那是改智能体的前置动作。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class AgentEvalService {

    private final AgentEvalCaseService caseService;
    private final AgentEvalSessionSampler sessionSampler;
    private final AgentEvalRunFacade runFacade;
    private final AgentEvalQualityFacade qualityFacade;
    private final AgentEvalSummaryService summaryService;

    // ==================== 套件 ====================

    /** 套件（可空）：无套件 = 该智能体「未评测」 */
    public AgentEvalSuite suiteOf(String agentId) {
        return caseService.suiteOf(agentId);
    }

    /** 套件与用例清单（评测集 Tab）；可读校验与其他读端点同源——不可见的智能体一律 404，不回落空套件 */
    public AgentEvalSuiteDetailVo suiteDetail(String agentId) {
        return caseService.suiteDetail(agentId);
    }

    /** 创建/更新套件设置（门槛/通过分/启停/名称）；首个用例建议走 cases 接口 */
    public AgentEvalSuite saveSuite(String agentId, Map<String, Object> body) {
        return caseService.saveSuite(agentId, body);
    }

    // ==================== 用例 ====================

    /** 用例清单（enabledFilter: null=全部 / 1=可运行——启用且已采纳，待复核不参与运行与门禁） */
    public List<AgentEvalCase> casesOf(String suiteId, Integer enabledFilter) {
        return caseService.casesOf(suiteId, enabledFilter);
    }

    /** 批量用例维护：{add:[...], update:[...], delete:[ids]}，一端点收口（前端评测集 Tab 增删改） */
    public AgentEvalCaseMutationVo mutateCases(String agentId, JSONObject body) {
        return caseService.mutateCases(agentId, body);
    }

    /**
     * 从会话采样生成用例（plan §3.6 会话采样 + P2-a 复核闸）：智能体最近的真实问答里挑
     * 「有知识块/文档引用」的轮次，问题 + 该轮实际引用作为期望引用；差评（rating=0）优先，同问题去重。
     * 采样落 pending 待复核（不自动参与运行/门禁），并存原轮回答快照供复核对照——
     * 依赖上文的半截话题与长任务题由人工在复核时丢弃，不做词表启发式。
     */
    public AgentEvalGenerateVo generateFromSessions(String agentId, JSONObject body) {
        return sessionSampler.generateFromSessions(agentId, body);
    }

    // ==================== 运行 ====================

    /** 启动回归（闸门：套件 / 用例数 / 每智能体 1 个 / 全局并发）；返回 run 行 */
    public AgentEvalRun startRun(String agentId, String trigger, List<String> caseIds, boolean allowSideEffects) {
        return startRun(agentId, trigger, caseIds, allowSideEffects, null);
    }

    /**
     * 启动回归；{@code revision} 非空时按该历史版本快照执行（不修改线上智能体）。
     * <p>评测的历史重测/对比必须走 revision，不得回滚线上配置——回滚会改变其它会话下一轮看到的智能体。
     */
    public AgentEvalRun startRun(String agentId, String trigger, List<String> caseIds,
                                 boolean allowSideEffects, Integer revision) {
        return runFacade.startRun(agentId, trigger, caseIds, allowSideEffects, revision);
    }

    /** 运行历史（分页，McpController 同款手工 offset 口径） */
    public AgentEvalRunPageVo runsOf(String agentId, int page, int size) {
        return runFacade.runsOf(agentId, page, size);
    }

    /** 单次运行详情（逐条结果 + 期望引用标题对照，供失败展开直接看「为什么」） */
    public AgentEvalRunDetailVo runDetail(String runId) {
        return runFacade.runDetail(runId);
    }

    /** 取消运行：置标记 + 叫停在跑题；运行不在本实例时把残留 running 行就地收口 */
    public AgentEvalCancelVo cancelRun(String runId) {
        return runFacade.cancelRun(runId);
    }

    // ==================== 对比 ====================

    /** 两次运行对比（plan §6.4 口径：两次运行逐用例对比，不比较绝对版本配置） */
    public AgentEvalCompareVo compare(String agentId, String runAId, String runBId) {
        return qualityFacade.compare(agentId, runAId, runBId);
    }

    /** 设为基线：把指定成功运行标记为该智能体「较上版」的比较锚点（落在最近一次成功运行上） */
    public AgentEvalBaselineVo setBaseline(String agentId, String runId) {
        return qualityFacade.setBaseline(agentId, runId);
    }

    // ==================== 门禁 ====================

    /** 门禁状态（列表与详情共用判据，编辑器保存前查询同源） */
    public AgentEvalGateVo gateStatus(String agentId) {
        return qualityFacade.gateStatus(agentId);
    }

    /** 保存前检查：门禁状态 + 本次保存的字段级 diff（不落任何数据）。门禁恒为提示档：只弹检查不拦保存。 */
    public AgentEvalGateVo gateCheck(String agentId, Map<String, Object> payload) {
        return qualityFacade.gateCheck(agentId, payload);
    }

    // ==================== 总览 ====================

    /** 评测总览：可见智能体逐行门禁状态 + 汇总统计 + 近 6 周趋势 + 最近回归 */
    public AgentEvalSummaryVo summary() {
        return summaryService.summary();
    }

    // ==================== 启动清理 ====================

    /** 重启残留：running → failed（进程没了，闸门与轮次都不在了；结果保留已完成部分） */
    public int markInterruptedRuns() {
        return runFacade.markInterruptedRuns();
    }
}
