package com.wenqu.ai.service.eval;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.springframework.stereotype.Service;
import com.wenqu.ai.vo.eval.EvalCaseMutationVo;
import com.wenqu.ai.vo.eval.EvalFollowupVo;
import com.wenqu.ai.service.retrieval.RetrievalFollowupEvalService;
import lombok.RequiredArgsConstructor;

/**
 * 检索量化评估：评估集（问题→期望知识块）→ 批量参数组对比 → recall@k/MRR/命中率
 * + 弃用过滤正确性断言 + 深度思考多路检索（normal vs multi）对比。
 * 参数覆盖走 ConfigService 线程局部 override，不写 DB 不污染当前配置。
 */
@Service
@RequiredArgsConstructor
public class RetrievalEvaluationService {

    // ==================== 数据模型 ====================

    public record EvalCase(String id, String question, List<String> expectedKnowledgeIds, String note,
                           String answerability, String expectedAction,
                           Map<String, Integer> relevance) {
        public EvalCase(String id, String question, List<String> expectedKnowledgeIds, String note) {
            this(id, question, expectedKnowledgeIds, note, "answerable_in_scope", "answer", Map.of());
        }

        public boolean answerable() {
            return answerability == null || "answerable_in_scope".equals(answerability);
        }
    }

    /** 评估集（staleExpected=生成时剔除的已失效期望知识块数，供判断标签质量） */
    public record EvalSet(int version, String generatedAt, List<EvalCase> cases, int staleExpected) {}

    /** 评估参数组（null 表示不覆盖该项，用当前配置） */
    public record EvalParams(String name, String mode,
                             Double vectorWeight, Double keywordWeight,
                             Double vecThreshold, Integer keywordLimit, Integer topK,
                             Boolean rerankEnabled, String lowConfidencePolicy, Double top1Floor) {
        /** 转 ConfigService 线程局部 override map（null 项跳过） */
        public Map<String, String> toOverrides() {
            Map<String, String> m = new LinkedHashMap<>();
            if (vectorWeight != null){ m.put("retrieval.vectorWeight", String.valueOf(vectorWeight)); }
            if (keywordWeight != null){ m.put("retrieval.keywordWeight", String.valueOf(keywordWeight)); }
            if (vecThreshold != null){ m.put("retrieval.vecThreshold", String.valueOf(vecThreshold)); }
            if (keywordLimit != null){ m.put("retrieval.keywordLimit", String.valueOf(keywordLimit)); }
            if (topK != null){ m.put("retrieval.vectorTopK", String.valueOf(topK)); }
            // rerankEnabled 仅 false=强制关有语义（重排本就是「库绑了模型才重排」，评测组只能关、不能开）
            if (Boolean.FALSE.equals(rerankEnabled)){ m.put("rerank.enabled", "false"); }
            if (lowConfidencePolicy != null){ m.put("retrieval.lowConfidencePolicy", lowConfidencePolicy); }
            if (top1Floor != null){ m.put("retrieval.top1Floor", String.valueOf(top1Floor)); }
            return m;
        }
    }

    public record HitInfo(String knowledgeId, String docId, String title, double score,
                          Double rerankScore, String kbId) {
        public HitInfo(String knowledgeId, String docId, String title, double score) {
            this(knowledgeId, docId, title, score, null, null);
        }
    }

    public record CaseResult(String id, String question, List<String> expected,
                             List<HitInfo> hits, Map<String, Double> recallAtK, double mrr,
                             int firstRank, Map<String, Integer> hitRanks,
                             int gateKept, boolean lowConfidence) {}

    public record GroupResult(String name, String mode, EvalParams params,
                              Map<String, Double> metrics, List<CaseResult> cases,
                              Map<String, Object> layers) {}

    public record EvalResult(List<GroupResult> groups, List<Integer> kList,
                             Map<String, Object> deprecatedCheck, List<String> timedOutGroups, long elapsedMs,
                             int staleExpected) {}

    /** 回放存活校验结果：cases=过滤后可执行列表，stale=剔除的失效期望标签数，skipped=全失效跳过的 case 数 */
    public record Revalidated(List<EvalCase> cases, int stale, int skipped) {}

    /** 自动体检结果：report=报告字段，group=本次参数组结果（空评估集/失败时可为 null）。 */
    public record AutoCheckOutcome(Map<String, Object> report, GroupResult group) {
    }

    private final RetrievalEvalCatalogSupport catalogSupport;
    private final RetrievalEvalEngine engine;
    private final RetrievalEvalRunOrchestrator orchestrator;
    private final RetrievalFollowupEvalService followupEvalService;
    private final RetrievalEvalAutoCheckService autoCheckService;
    private final RetrievalAnswerEvalService answerEvalService;

    // ==================== 评估集 ====================

    /** 从历史问答回放生成评估集（落 DB，按版本演进）。 */
    public EvalSet generate(int maxCases) {
        return catalogSupport.generate(maxCases);
    }

    /** 读取当前评估集（DB 首版；无评估集返回空集）。 */
    public EvalSet load() {
        return catalogSupport.load();
    }

    /** 差评回流：追加单条用例（DB，按问题去重）。 */
    public EvalCaseMutationVo addCase(String question, List<String> knowledgeIds) {
        return catalogSupport.addCase(question, knowledgeIds);
    }

    // ==================== 运行评估 ====================

    /**
     * 批量运行评估：每组参数一个线程，线程内 putOverrides → 逐 case 检索 → finally clear。
     * mode=normal 单路检索；mode=multi 多路（确定性拆子问题）合并，模拟深度思考检索阶段。
     */
    public EvalResult run(List<EvalCase> cases, List<EvalParams> groups, List<Integer> kList) {
        // 默认按调用者身份执行：HTTP 触发时即当前登录用户，检索可见性与生产问答同源
        return run(cases, groups, kList, com.wenqu.ai.util.RequestUser.uid());
    }

    /**
     * asUid：评测执行身份。检索层按该用户可读范围过滤文档（loadVisibleDocIdsOfHits 读 RequestUser），
     * 评测线程池不继承请求线程的 ThreadLocal，必须显式装载到每个执行线程（finally 清理）。
     */
    public EvalResult run(List<EvalCase> cases, List<EvalParams> groups, List<Integer> kList, String asUid) {
        return run(cases, groups, kList, asUid, null);
    }

    /**
     * scopeKbIds 与生产检索同语义：null=全库探索，空集合=无可见库，非空集合=限定知识库。
     * 只透传给检索层，不改变评估集期望块集合；期望块越界由评估集生成阶段负责。
     */
    public EvalResult run(List<EvalCase> cases, List<EvalParams> groups, List<Integer> kList, String asUid,
                          Collection<String> scopeKbIds) {
        return orchestrator.run(cases, groups, kList, asUid, scopeKbIds);
    }

    /**
     * 评估回放的期望块存活校验（与 generate 时口径一致）：文档删除/重解析后旧 ID 失效，
     * 若不剔除会让 recall 永久 <1 被误报"下滑"。失效标签剔除、全失效的 case 跳过不参与指标。
     * 校验整体异常时回退原始列表（宁多跑不丢样本）。
     */
    public Revalidated revalidateExpected(List<EvalCase> cases) {
        return catalogSupport.revalidateExpected(cases);
    }

    /** 跑一个参数组的入参包。 */
    public record GroupRunRequest(EvalParams params, List<EvalCase> cases, List<Integer> ks,
                                  Set<String> deprecatedIds, List<String> violations,
                                  BooleanSupplier cancelled, Consumer<CaseResult> onCase,
                                  Collection<String> scopeKbIds) {
    }

    /**
     * 跑一个参数组。cancelled 在每个 case 之间检查（异步运行取消用）；
     * onCase 用于逐题落库/推进度，传 null 表示只聚合结果。
     */
    public GroupResult runGroup(GroupRunRequest req) {
        return engine.runGroup(new RetrievalEvalEngine.RunSpec(
                req.params(), req.cases(), req.ks(), req.deprecatedIds(), req.violations(),
                req.cancelled(), req.onCase(), req.scopeKbIds()));
    }

    /**
     * 追问改写评估：从指定会话回放「前文 + 用户问题」，同一批用例对比改写开/关的 recall / MRR。
     *
     * <p>用例构造与检索评估同口径：用户问题的期望资料取该轮回答的引用来源（知识块 id），
     * 只保留仍存活的块；前缀取该问题之前的最近 6 条消息（没有前文的轮次不算追问）。
     * <p>改写路由：`rewrite(question)` 成功 → `searchMulti([改写词, 原词])` + 用改写词重排；
     * 未改写（含超时/失败）→ 与基线同一份结果，保证对比只反映「改写是否带来增量」。
     */
    public EvalFollowupVo runFollowUpEval(String sessionId, int maxCases, String modelRef, String uid) {
        return followupEvalService.runFollowUpEval(sessionId, maxCases, modelRef, uid);
    }

    /** 已弃用文档（status=1）的知识块 ID 集合 */
    public Set<String> loadDeprecatedKnowledgeIds() {
        return catalogSupport.loadDeprecatedKnowledgeIds();
    }

    // ==================== 自动体检（周期任务 + 看板手动触发共用） ====================

    /**
     * 用"当前线上参数"跑全量评估集，与上期报告（config 键 eval.lastReport）对比核心指标：
     * 任一指标相对跌幅超阈值（eval.autoThresholdPct，默认 10%）→ status=decline（看板红黄灯依据）。
     * 评估集为空/无上期基线时不判退化，只记录现状。结果写回 eval.lastReport 供看板展示。
     */
    public synchronized AutoCheckOutcome runAutoCheck(String configFingerprint) {
        return autoCheckService.runAutoCheck(configFingerprint);
    }

    /**
     * 最近一次自动体检报告（从未跑过返回 null）。
     * <p>参数指纹护栏已随检索全局默认值层退役（2026-11-14）：检索参数不再有全局层可改，
     * 评估集标识与期望标签漂移两道护栏仍覆盖「样本不可比」的情形。
     */
    public Map<String, Object> lastAutoReport() {
        return autoCheckService.lastAutoReport();
    }

    /**
     * 运行历史落库后，把 runId 补写进最近一次自动体检报告。
     *
     * <p>报告在 {@link #runAutoCheck(String)} 内先落库，而运行行要到之后才创建，
     * 因此报告里的 runId 需要回填；看板靠它把「变更前那次体检」当作前后对比基线。</p>
     */
    public void stampLastReportRunId(String runId) {
        autoCheckService.stampLastReportRunId(runId);
    }

    /**
     * LLM 评判检索充分性：对每个 case 用当前线上参数检索 top 命中，由评判模型判"命中资料是否足以直接回答该问题"，
     * 汇总为 judgeScore（0~1）。这是对 recall@k 的补充：recall 度量"期望块是否在结果里"，judge 度量"用户能否从结果得到答案"。
     * 证据窗口与产品上下文一致（context.maxContextHits 条，默认 8）：只给 top3 会把真实可答的 case 判成"不足"，系统性低估。
     * 评判模型由 eval.judgeModel 独立配置（无全局兜底）；未配置时无法计算，返回 null（体检结果标注跳过）。
     * 单 case 单次调用；检索无命中按"不足以回答"计（退化检索正是该指标要暴露的）；失败的单 case 跳过不计。
     * 返回 null 表示无法计算（空集/未配置评判模型/全部失败）。
     */
    public Double judgeCoverage(List<EvalCase> cases) {
        return answerEvalService.judgeCoverage(cases);
    }

    // ==================== 答案级评测（忠实度 / 答案相关性，LLM 评判） ====================

    /**
     * 启动答案级评测（异步执行，进度与结果经 {@link #answerEvalStatus()} 轮询）。
     * 每条用例：检索 → 生成回答（复用评判模型 eval.judgeModel）→ 评判模型一次调用打两维分。
     * 计费敏感：手动触发、用例数硬上限 50，不进自动体检。
     *
     * @return runId；null = 已有评测在跑（前端提示稍后再试）
     */
    public String startAnswerEval(int caseCount) {
        return startAnswerEval(caseCount, null);
    }

    /**
     * 启动答案级评测；caseIds 非空时只评测所选用例（前端从检索落空/低分题带入），
     * 避免「永远只测前 N 条」。
     */
    public synchronized String startAnswerEval(int caseCount, List<String> caseIds) {
        return answerEvalService.startAnswerEval(caseCount, caseIds, this::load);
    }

    /** 答案评测进度与最近报告（轮询入口；running=true 时前端按 progress 展示进度条） */
    public com.wenqu.ai.vo.eval.EvalAnswerStatusVo answerEvalStatus() {
        return answerEvalService.answerEvalStatus();
    }
}
