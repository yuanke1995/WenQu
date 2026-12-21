package com.wenqu.ai.vo.eval;

import com.wenqu.ai.model.RetrievalEvalCase;
import com.wenqu.ai.service.RetrievalEvalGroupExecutor;
import com.wenqu.ai.service.RetrievalEvaluationService;

import java.util.List;
import java.util.Map;

/** 检索评估汇总收口的输入参数包：运行标识、起止/进度、分组结果与用例索引。 */
public record RetrievalEvalFinishInput(String runId, long start, boolean cancelled, int done, int total,
                                       RetrievalEvalGroupExecutor.GroupRunOutcome outcome,
                                       RetrievalEvaluationService.Revalidated revalidated,
                                       List<RetrievalEvalCase> caseEntities,
                                       Map<String, RetrievalEvalCase> caseById, List<Integer> ks) {
}
