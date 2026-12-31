package com.wenqu.ai.run;

/** 答复端点结果。 */
public enum AnswerOutcome {
    ACCEPTED,
    IDEMPOTENT,
    CONFLICT,
    TERMINAL,
    NOT_FOUND
}
