package com.wenqu.ai.service.eval;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.mapper.RetrievalEvalResultMapper;
import com.wenqu.ai.model.RetrievalEvalCase;
import com.wenqu.ai.model.RetrievalEvalResult;
import com.wenqu.ai.model.RetrievalEvalRun;
import com.wenqu.ai.service.task.TaskEventHub;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 检索评估逐题结果落库协作者：单题成功与否都推进完成计数。
 *
 * <p>从 {@link RetrievalEvalRunner} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RetrievalEvalCasePersister {

    private final RetrievalEvalResultMapper resultMapper;
    private final TaskEventHub eventHub;

    /** 落库单题结果；异常只告警不中断运行，最后推进完成计数。 */
    public void persist(RetrievalEvalRun run, RetrievalEvaluationService.EvalParams group,
                        RetrievalEvaluationService.CaseResult c, Map<String, RetrievalEvalCase> caseById,
                        AtomicInteger done) {
        try {
            RetrievalEvalResult r = new RetrievalEvalResult();
            r.setRunId(run.getId());
            r.setGroupName(group.name());
            r.setGroupMode(group.mode());
            r.setCaseId(c.id());
            r.setQuestion(trim(c.question(), 2000));
            RetrievalEvalCase source = caseById.get(c.id());
            if (source != null) {
                r.setAnswerability(source.getAnswerability());
                r.setExpectedAction(source.getExpectedAction());
                r.setQrelsJson(source.getQrelsJson());
            }
            r.setExpectedIds(JSON.toJSONString(c.expected()));
            r.setHitsJson(JSON.toJSONString(c.hits().stream().limit(20).map(h -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("knowledgeId", h.knowledgeId());
                m.put("docId", h.docId());
                m.put("title", h.title());
                m.put("score", h.score());
                m.put("rerankScore", h.rerankScore());
                m.put("kbId", h.kbId());
                return m;
            }).toList()));
            r.setRecallJson(JSON.toJSONString(c.recallAtK()));
            r.setMrr(c.mrr());
            r.setFirstRank(c.firstRank());
            r.setExpectedCount(c.expected().size());
            r.setHitCount(c.hitRanks().size());
            resultMapper.insert(r);
        } catch (Exception e) {
            log.warn("[FAIL-LOUD] 检索评估逐题结果落库失败 run={} case={}: {}",
                    run.getId(), c.id(), e.getMessage());
        }
        int finished = done.incrementAndGet();
        eventHub.publishEvalRun(run.getId(), true, finished);
    }

    private static String trim(String s, int max) {
        if (s == null){ return null; }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
