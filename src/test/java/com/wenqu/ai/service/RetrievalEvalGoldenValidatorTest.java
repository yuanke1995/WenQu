package com.wenqu.ai.service;

import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.RetrievalEvalCase;
import com.wenqu.ai.service.eval.RetrievalEvalGoldenValidator;

class RetrievalEvalGoldenValidatorTest {

    @Test
    void derivingDefaultActionKeepsFiveTypesMutuallyExclusive() {
        assertEquals("answer", RetrievalEvalGoldenValidator.normalizeAction("answerable_in_scope", null));
        assertEquals("abstain", RetrievalEvalGoldenValidator.normalizeAction("unanswerable_in_scope", null));
        assertEquals("route", RetrievalEvalGoldenValidator.normalizeAction("out_of_scope", null));
        assertEquals("deny", RetrievalEvalGoldenValidator.normalizeAction("permission_denied", null));
        assertEquals("correct_premise", RetrievalEvalGoldenValidator.normalizeAction("false_premise", null));
        assertThrows(BizException.class,
                () -> RetrievalEvalGoldenValidator.normalizeAction("unanswerable_in_scope", "answer"));
    }

    @Test
    void answerableCaseRequiresGoldQrel() {
        RetrievalEvalCase c = new RetrievalEvalCase();
        c.setAnswerability("answerable_in_scope");
        c.setExpectedAction("answer");
        c.setQrelsJson("[]");
        assertThrows(BizException.class, () -> RetrievalEvalGoldenValidator.validate(c));

        c.setQrelsJson(RetrievalEvalGoldenValidator.normalizeQrels(null, List.of("k1")));
        RetrievalEvalGoldenValidator.validate(c);
        assertTrue(RetrievalEvalGoldenValidator.hasRole(c.getQrelsJson(), "gold"));
    }

    @Test
    void outOfScopeCaseCannotCarryGoldQrel() {
        JSONObject body = new JSONObject();
        body.put("answerability", "out_of_scope");
        body.put("needsReview", 0);
        body.put("qrels", List.of(JSON.parseObject("{\"knowledgeId\":\"k1\",\"role\":\"gold\",\"relevance\":2}")));
        RetrievalEvalCase c = new RetrievalEvalCase();
        RetrievalEvalGoldenValidator.apply(c, body, List.of());
        assertThrows(BizException.class, () -> RetrievalEvalGoldenValidator.validate(c));
    }
}
