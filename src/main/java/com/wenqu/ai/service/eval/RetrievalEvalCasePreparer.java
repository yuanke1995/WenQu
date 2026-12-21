package com.wenqu.ai.service.eval;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.model.RetrievalEvalCase;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 检索评估用例准备协作者：筛选可评估用例、计算官方期望块、装载黄金标注并复核期望块是否仍有效。
 *
 * <p>从 {@link RetrievalEvalRunner} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class RetrievalEvalCasePreparer {

    private final RetrievalEvaluationService evaluationService;

    /** 把评估集用例转成可执行用例并复核期望块（返回 revalidated 结果）。 */
    public RetrievalEvaluationService.Revalidated prepare(List<RetrievalEvalCase> caseEntities) {
        List<RetrievalEvaluationService.EvalCase> cases = caseEntities.stream()
                .filter(RetrievalEvalCasePolicy::isEvaluable)
                .map(c -> new RetrievalEvaluationService.EvalCase(
                        c.getId(), c.getQuestion(),
                        officialExpected(c), c.getNote(),
                        c.getAnswerability(), c.getExpectedAction(),
                        RetrievalEvalGoldenValidator.relevanceOf(c.getQrelsJson(),
                                officialExpected(c))))
                .toList();
        return evaluationService.revalidateExpected(cases);
    }

    /** 官方期望知识块：优先取 qrels 里 role=gold 的块，否则回落到 expectedKnowledgeIds。 */
    private List<String> officialExpected(RetrievalEvalCase c) {
        JSONArray qrels = JSON.parseArray(c.getQrelsJson());
        if (qrels == null || qrels.isEmpty()){ return RetrievalEvalRunner.parseIds(c.getExpectedKnowledgeIds()); }
        List<String> gold = new ArrayList<>();
        for (int i = 0; i < qrels.size(); i++) {
            JSONObject qrel = qrels.getJSONObject(i);
            if (qrel != null && "gold".equals(qrel.getString("role"))
                    && qrel.getString("knowledgeId") != null) {
                gold.add(qrel.getString("knowledgeId"));
            }
        }
        return gold.isEmpty() ? RetrievalEvalRunner.parseIds(c.getExpectedKnowledgeIds()) : gold;
    }
}
