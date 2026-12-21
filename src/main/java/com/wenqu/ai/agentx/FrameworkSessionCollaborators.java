package com.wenqu.ai.agentx;

/**
 * FrameworkSessions 内部协作者装配结果（仅用于构造期传参）。
 */
record FrameworkSessionCollaborators(FrameworkSessionStore store, FrameworkSessionLookup lookup,
                                     FrameworkSessionFeatures features,
                                     FrameworkSessionLifecycle lifecycle,
                                     FrameworkPendingService pending,
                                     FrameworkAnswerService answer,
                                     FrameworkSessionOpener opener) {
}
