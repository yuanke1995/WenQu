package com.wenqu.ai.service.eval;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import com.wenqu.ai.model.RetrievalEvalResult;

class RetrievalEvalRegressionServiceTest {

    @Test
    void answerableMissIsFailure() {
        RetrievalEvalResult r = result("answerable_in_scope", "{\"recall@5\":0}", 0, 0);
        assertThat(RetrievalEvalRegressionService.failureKind(r)).isEqualTo("miss");
    }

    @Test
    void answerableLowRecallIsFailure() {
        RetrievalEvalResult r = result("answerable_in_scope", "{\"recall@5\":0.25}", 2, 1);
        assertThat(RetrievalEvalRegressionService.failureKind(r)).isEqualTo("low");
    }

    @Test
    void answerableHealthyOrMissingMetricIsNotFailure() {
        assertThat(RetrievalEvalRegressionService.failureKind(
                result("answerable_in_scope", "{\"recall@5\":1}", 1, 2))).isNull();
        assertThat(RetrievalEvalRegressionService.failureKind(
                result("answerable_in_scope", null, 1, 2))).isNull();
    }

    @Test
    void nonAnswerableWithEvidenceIsFalseAnswer() {
        assertThat(RetrievalEvalRegressionService.failureKind(
                result("out_of_scope", "{\"recall@5\":0}", 0, 3))).isEqualTo("false_answer");
        assertThat(RetrievalEvalRegressionService.failureKind(
                result("unanswerable_in_scope", null, 2, 0))).isEqualTo("false_answer");
    }

    @Test
    void nonAnswerableWithoutEvidenceIsNotFailure() {
        assertThat(RetrievalEvalRegressionService.failureKind(
                result("permission_denied", "{\"recall@5\":0}", 0, 0))).isNull();
    }

    @Test
    void executionErrorAndBadJsonAreTolerated() {
        RetrievalEvalResult error = result("answerable_in_scope", "{\"recall@5\":0}", 0, 0);
        error.setError("boom");
        assertThat(RetrievalEvalRegressionService.failureKind(error)).isNull();

        RetrievalEvalResult bad = result("answerable_in_scope", "not-json", 0, 1);
        assertThat(RetrievalEvalRegressionService.recall5(bad)).isNull();
        assertThat(RetrievalEvalRegressionService.failureKind(bad)).isNull();
        assertThat(RetrievalEvalRegressionService.hitCount("not-json")).isZero();
    }

    private static RetrievalEvalResult result(String answerability, String recallJson,
                                              int firstRank, int hitCount) {
        RetrievalEvalResult r = new RetrievalEvalResult();
        r.setAnswerability(answerability);
        r.setRecallJson(recallJson);
        r.setFirstRank(firstRank);
        r.setHitsJson(hits(hitCount));
        return r;
    }

    private static String hits(int count) {
        if (count <= 0) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"title\":\"h").append(i).append("\"}");
        }
        return sb.append(']').toString();
    }
}
