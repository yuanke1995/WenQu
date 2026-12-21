package com.wenqu.ai.vo.eval;

import com.wenqu.ai.model.RetrievalEvalCase;
import com.wenqu.ai.service.eval.RetrievalEvalGroupExecutor;
import com.wenqu.ai.service.eval.RetrievalEvaluationService;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/** 检索评估汇总收口的输入参数包：运行标识、起止/进度、分组结果与用例索引。 */
@Schema(description = "检索评估运行收口参数包（内部参数包）")
public record RetrievalEvalFinishInput(
        @Schema(description = "运行 ID") String runId,
        @Schema(description = "开始时间戳（毫秒）") long start,
        @Schema(description = "是否已被取消") boolean cancelled,
        @Schema(description = "已完成用例数") int done,
        @Schema(description = "总用例数") int total,
        @Schema(description = "各参数组执行结果") RetrievalEvalGroupExecutor.GroupRunOutcome outcome,
        @Schema(description = "用例复核结果") RetrievalEvaluationService.Revalidated revalidated,
        @Schema(description = "候选用例实体") List<RetrievalEvalCase> caseEntities,
        @Schema(description = "按用例 ID 索引的用例实体") Map<String, RetrievalEvalCase> caseById,
        @Schema(description = "评估的召回条数档位") List<Integer> ks) {
}
