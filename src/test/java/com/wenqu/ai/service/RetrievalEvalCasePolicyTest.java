package com.wenqu.ai.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import com.wenqu.ai.model.RetrievalEvalCase;
import com.wenqu.ai.service.eval.RetrievalEvalCasePolicy;

class RetrievalEvalCasePolicyTest {

    @Test
    void onlyEnabledConfirmedAnswerableCaseIsRunnable() {
        RetrievalEvalCase c = new RetrievalEvalCase();
        c.setEnabled(1);
        c.setNeedsReview(0);
        c.setAnswerability("answerable_in_scope");
        assertTrue(RetrievalEvalCasePolicy.isRunnable(c));

        c.setEnabled(0);
        assertFalse(RetrievalEvalCasePolicy.isRunnable(c));
        c.setEnabled(1);

        c.setNeedsReview(1);
        assertFalse(RetrievalEvalCasePolicy.isRunnable(c));
        c.setNeedsReview(0);

        c.setAnswerability("unanswerable_in_scope");
        assertFalse(RetrievalEvalCasePolicy.isRunnable(c));
        assertTrue(RetrievalEvalCasePolicy.isEvaluable(c));

        c.setNeedsReview(1);
        assertFalse(RetrievalEvalCasePolicy.isEvaluable(c));
    }
}
