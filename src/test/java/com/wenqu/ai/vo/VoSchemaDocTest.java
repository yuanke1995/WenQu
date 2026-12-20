package com.wenqu.ai.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 响应 VO 必须带 Swagger 字段说明（棘轮：只许变好，不许变坏）。
 *
 * <p>为什么需要这条：VO 化之后接口形状从「前端看着代码猜」变成「有类型可查」，
 * 但如果字段没有 {@code @Schema} 说明，Swagger UI 上只有一串裸字段名——
 * {@code status} 是 0/1 还是 0/1/2/3、{@code tokensThisMonth} 是本月还是累计，
 * 全靠读实现猜，等于把「看懂接口」的成本从后端转给了每个集成方。
 *
 * <p>校验两件事：类上要有说明；每个 record 组件都要有说明。
 * 存量清单见 {@code GRANDFATHERED}，策略与 Checkstyle 白名单一致——修好一个删一个。
 */
class VoSchemaDocTest {

    /** 存量未补注释的 VO（棘轮：只减不增）。新增 VO 一律不许进这张表。 */
    private static final List<String> GRANDFATHERED = List.of(
            // 待补（按域分批推进）
            "com.wenqu.ai.vo.eval.EvalAnswerStatusVo",
            "com.wenqu.ai.vo.eval.EvalBaselineVo",
            "com.wenqu.ai.vo.eval.EvalCancelVo",
            "com.wenqu.ai.vo.eval.EvalCaseCountsVo",
            "com.wenqu.ai.vo.eval.EvalCaseMutationVo",
            "com.wenqu.ai.vo.eval.EvalCasePageVo",
            "com.wenqu.ai.vo.eval.EvalCaseRowVo",
            "com.wenqu.ai.vo.eval.EvalCompareCountsVo",
            "com.wenqu.ai.vo.eval.EvalCompareRowVo",
            "com.wenqu.ai.vo.eval.EvalCompareVo",
            "com.wenqu.ai.vo.eval.EvalExpectedTitleVo",
            "com.wenqu.ai.vo.eval.EvalExportCaseVo",
            "com.wenqu.ai.vo.eval.EvalExportCasesVo",
            "com.wenqu.ai.vo.eval.EvalExportRunVo",
            "com.wenqu.ai.vo.eval.EvalFollowupCaseVo",
            "com.wenqu.ai.vo.eval.EvalFollowupVo",
            "com.wenqu.ai.vo.eval.EvalGenerateResultVo",
            "com.wenqu.ai.vo.eval.EvalGovernanceVo",
            "com.wenqu.ai.vo.eval.EvalIssueRowVo",
            "com.wenqu.ai.vo.eval.EvalOverviewIssuesVo",
            "com.wenqu.ai.vo.eval.EvalOverviewVo",
            "com.wenqu.ai.vo.eval.EvalRegressionItemVo",
            "com.wenqu.ai.vo.eval.EvalRegressionVo",
            "com.wenqu.ai.vo.eval.EvalResultRowVo",
            "com.wenqu.ai.vo.eval.EvalResultsPageVo",
            "com.wenqu.ai.vo.eval.EvalRunDetailVo",
            "com.wenqu.ai.vo.eval.EvalRunEntityVo",
            "com.wenqu.ai.vo.eval.EvalRunPageVo",
            "com.wenqu.ai.vo.eval.EvalRunStartVo",
            "com.wenqu.ai.vo.eval.EvalRunSummaryVo",
            "com.wenqu.ai.vo.eval.EvalScheduleVo",
            "com.wenqu.ai.vo.eval.EvalSetDetailVo",
            "com.wenqu.ai.vo.eval.EvalSetVo",
            "com.wenqu.ai.vo.eval.EvalStartedVo",
            "com.wenqu.ai.vo.eval.EvalTrendPointVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalBaselineVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalCancelVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalCaseMutationVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalCaseVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalCompareCountsVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalCompareMetricsVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalCompareRowVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalCompareVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalGateVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalGenerateVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalRecentRunVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalResultVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalRunBriefVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalRunDetailVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalRunPageVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalRunVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalRunningVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalSuiteBriefVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalSuiteDetailVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalSuiteVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalSummaryRowVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalSummaryVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalTodoVo",
            "com.wenqu.ai.vo.agenteval.AgentEvalTrendPointVo",
            "com.wenqu.ai.vo.kb.KbAgentRefVo",
            "com.wenqu.ai.vo.kb.KbArchiveVo",
            "com.wenqu.ai.vo.kb.KbBriefVo",
            "com.wenqu.ai.vo.kb.KbCoverageVo",
            "com.wenqu.ai.vo.kb.KbFeedbackVo",
            "com.wenqu.ai.vo.kb.KbGraphStatVo",
            "com.wenqu.ai.vo.kb.KbIdVo",
            "com.wenqu.ai.vo.kb.KbInsightsVo",
            "com.wenqu.ai.vo.kb.KbMissVo",
            "com.wenqu.ai.vo.kb.KbOverviewRowVo",
            "com.wenqu.ai.vo.kb.KbOverviewStatsVo",
            "com.wenqu.ai.vo.kb.KbOverviewVo",
            "com.wenqu.ai.vo.kb.KbParseEngineVo",
            "com.wenqu.ai.vo.kb.KbParseEnginesVo",
            "com.wenqu.ai.vo.kb.KbProbeVo",
            "com.wenqu.ai.vo.kb.KbRecentVo",
            "com.wenqu.ai.vo.kb.KbRowVo",
            "com.wenqu.ai.vo.kb.KbTopDocVo",
            "com.wenqu.ai.vo.kb.KbTrendPointVo",
            "com.wenqu.ai.vo.kb.KbUnmatchedVo",
            "com.wenqu.ai.vo.provider.ProviderClearedSessionsVo",
            "com.wenqu.ai.vo.provider.ProviderGroupVo",
            "com.wenqu.ai.vo.provider.ProviderMatrixEntryVo",
            "com.wenqu.ai.vo.provider.ProviderMatrixGroupVo",
            "com.wenqu.ai.vo.provider.ProviderModelBriefVo",
            "com.wenqu.ai.vo.provider.ProviderModelOptionVo",
            "com.wenqu.ai.vo.provider.ProviderModelRowVo",
            "com.wenqu.ai.vo.provider.ProviderProbeVo",
            "com.wenqu.ai.vo.provider.ProviderReasoningDialectVo",
            "com.wenqu.ai.vo.provider.ProviderReasoningSuggestionVo",
            "com.wenqu.ai.vo.provider.ProviderReferenceVo",
            "com.wenqu.ai.vo.provider.ProviderReferencesVo",
            "com.wenqu.ai.vo.provider.ProviderRemoteModelVo",
            "com.wenqu.ai.vo.provider.ProviderReplaceItemVo",
            "com.wenqu.ai.vo.provider.ProviderReplaceResultVo",
            "com.wenqu.ai.vo.provider.ProviderRowVo",
            "com.wenqu.ai.vo.provider.ProviderSavedVo",
            "com.wenqu.ai.vo.provider.ProviderUsageVo",
            "com.wenqu.ai.vo.provider.ProviderVerifyVo",
            "com.wenqu.ai.vo.graph.GraphBuildVo",
            "com.wenqu.ai.vo.graph.GraphChunkVo",
            "com.wenqu.ai.vo.graph.GraphClearVo",
            "com.wenqu.ai.vo.graph.GraphEntityDetailVo",
            "com.wenqu.ai.vo.graph.GraphEntityTripleVo",
            "com.wenqu.ai.vo.graph.GraphEntityVo",
            "com.wenqu.ai.vo.graph.GraphNeighborVo",
            "com.wenqu.ai.vo.graph.GraphRebuildTypesVo",
            "com.wenqu.ai.vo.graph.GraphRepairVo",
            "com.wenqu.ai.vo.graph.GraphSearchHitVo",
            "com.wenqu.ai.vo.graph.GraphStatusVo",
            "com.wenqu.ai.vo.graph.GraphTripleRowVo",
            "com.wenqu.ai.vo.graph.GraphTriplesVo",
            "com.wenqu.ai.vo.graph.GraphViewEdgeVo",
            "com.wenqu.ai.vo.graph.GraphViewNodeVo",
            "com.wenqu.ai.vo.graph.GraphViewTotalsVo",
            "com.wenqu.ai.vo.graph.GraphViewVo",
            "com.wenqu.ai.vo.workflow.WorkflowApiRunVo",
            "com.wenqu.ai.vo.workflow.WorkflowApprovalVo",
            "com.wenqu.ai.vo.workflow.WorkflowAutomationVo",
            "com.wenqu.ai.vo.workflow.WorkflowBriefVo",
            "com.wenqu.ai.vo.workflow.WorkflowConfigDefaultsVo",
            "com.wenqu.ai.vo.workflow.WorkflowEventTriggerVo",
            "com.wenqu.ai.vo.workflow.WorkflowExportVo",
            "com.wenqu.ai.vo.workflow.WorkflowListVo",
            "com.wenqu.ai.vo.workflow.WorkflowPublishVo",
            "com.wenqu.ai.vo.workflow.WorkflowRollbackVo",
            "com.wenqu.ai.vo.workflow.WorkflowRunVo",
            "com.wenqu.ai.vo.workflow.WorkflowTemplateVo",
            "com.wenqu.ai.vo.workflow.WorkflowUnpublishVo",
            "com.wenqu.ai.vo.workflow.WorkflowValidateVo",
            "com.wenqu.ai.vo.workflow.WorkflowVersionVo",
            "com.wenqu.ai.vo.workflow.WorkflowVo",
            "com.wenqu.ai.vo.workflow.WorkflowWebhookVo");

    private static final Path VO_ROOT = Path.of("src/main/java/com/wenqu/ai/vo");

    @Test
    @DisplayName("响应 VO 的类与每个字段都要有 @Schema 说明（棘轮）")
    void voFieldsDocumented() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Class<?> type : voClasses()) {
            if (GRANDFATHERED.contains(type.getName())) continue;
            if (type.getAnnotation(Schema.class) == null) {
                violations.add(type.getName() + "：类上缺 @Schema 说明");
            }
            if (!type.isRecord()) continue;
            for (RecordComponent rc : type.getRecordComponents()) {
                try {
                    Field f = type.getDeclaredField(rc.getName());
                    if (f.getAnnotation(Schema.class) == null) {
                        violations.add(type.getName() + "." + rc.getName() + "：字段缺 @Schema 说明");
                    }
                } catch (NoSuchFieldException e) {
                    violations.add(type.getName() + "." + rc.getName() + "：字段不可见");
                }
            }
        }
        assertTrue(violations.isEmpty(), "以下 VO 缺 Swagger 说明（新 VO 必须从第一天就带）：\n"
                + String.join("\n", violations));
    }

    @Test
    @DisplayName("白名单里不许留已修好的僵尸条目")
    void grandfatheredHasNoZombies() throws IOException {
        List<String> all = voClasses().stream().map(Class::getName).toList();
        List<String> zombies = GRANDFATHERED.stream().filter(n -> !all.contains(n)).toList();
        assertTrue(zombies.isEmpty(), "以下条目已不存在（请从 GRANDFATHERED 删除）：\n"
                + String.join("\n", zombies));
    }

    private static List<Class<?>> voClasses() throws IOException {
        List<Class<?>> out = new ArrayList<>();
        try (Stream<Path> files = Files.walk(VO_ROOT)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String rel = VO_ROOT.relativize(p).toString().replace('/', '.').replace(".java", "");
                try {
                    out.add(Class.forName("com.wenqu.ai.vo." + rel));
                } catch (ClassNotFoundException e) {
                    // 非响应类（如包级工具）忽略
                }
            }
        }
        return out;
    }
}
