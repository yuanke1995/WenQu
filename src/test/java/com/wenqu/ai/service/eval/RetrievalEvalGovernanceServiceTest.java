package com.wenqu.ai.service.eval;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import com.wenqu.ai.model.RetrievalEvalResult;

class RetrievalEvalGovernanceServiceTest {

    @Test
    void answerableCaseIsNeverFalseAnswerCandidate() {
        RetrievalEvalResult r = result("answerable_in_scope", "[{\"title\":\"a\"}]", 1);
        assertThat(RetrievalEvalGovernanceService.isFalseAnswerCandidate(r)).isFalse();
    }

    @Test
    void unanswerableCaseWithHitsIsCandidate() {
        RetrievalEvalResult r = result("unanswerable_in_scope", "[{\"title\":\"a\"}]", 0);
        assertThat(RetrievalEvalGovernanceService.isFalseAnswerCandidate(r)).isTrue();
    }

    @Test
    void unanswerableCaseWithFirstRankOnlyIsCandidate() {
        RetrievalEvalResult r = result("out_of_scope", "[]", 3);
        assertThat(RetrievalEvalGovernanceService.isFalseAnswerCandidate(r)).isTrue();
    }

    @Test
    void unanswerableCaseWithoutEvidenceIsNotCandidate() {
        RetrievalEvalResult r = result("permission_denied", "[]", 0);
        assertThat(RetrievalEvalGovernanceService.isFalseAnswerCandidate(r)).isFalse();
    }

    @Test
    void nullAnswerabilityDefaultsToAnswerable() {
        RetrievalEvalResult r = result(null, "[{\"title\":\"a\"}]", 0);
        assertThat(RetrievalEvalGovernanceService.isFalseAnswerCandidate(r)).isFalse();
    }

    @Test
    void hitCountToleratesBadJson() {
        assertThat(RetrievalEvalGovernanceService.hitCount(null)).isZero();
        assertThat(RetrievalEvalGovernanceService.hitCount("not-json")).isZero();
        assertThat(RetrievalEvalGovernanceService.hitCount("[{}]")).isEqualTo(1);
    }

    private static RetrievalEvalResult result(String answerability, String hitsJson, int firstRank) {
        RetrievalEvalResult r = new RetrievalEvalResult();
        r.setAnswerability(answerability);
        r.setHitsJson(hitsJson);
        r.setFirstRank(firstRank);
        return r;
    }
}
