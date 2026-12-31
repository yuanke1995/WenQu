package com.wenqu.ai.quota;

import java.util.Map;
import java.util.Set;

/** 配额维度常量与桶映射（维度命名只增不删；见设计 §2）。 */
public final class QuotaDimension {

    public static final String RATE_CHAT = "rate.chat";
    public static final String RATE_EMBEDDING = "rate.embedding";
    public static final String RATE_RETRIEVAL = "rate.retrieval";
    public static final String RATE_KB_WRITE = "rate.kbWrite";
    public static final String RATE_WORKFLOW_RUN = "rate.workflowRun";
    public static final String RATE_UPLOAD = "rate.upload";
    public static final String RATE_SHARE_READ = "rate.shareRead";
    public static final String CONCURRENCY_RUN = "concurrency.run";
    public static final String CONCURRENCY_CHILD = "concurrency.child";
    public static final String CONCURRENCY_WORKFLOW = "concurrency.workflow";
    public static final String SUSPENDED_RUN = "suspended.run";
    public static final String ALLOWANCE_SHARE_TURNS = "allowance.share.turns";
    public static final String ALLOWANCE_SHARE_TOKENS = "allowance.share.tokens";

    private static final Map<String, String> BUCKET_TO_DIMENSION = Map.of(
            "chat", RATE_CHAT,
            "embedding", RATE_EMBEDDING,
            "retrieval", RATE_RETRIEVAL,
            "kbWrite", RATE_KB_WRITE,
            "workflowRun", RATE_WORKFLOW_RUN,
            "upload", RATE_UPLOAD,
            "share-read", RATE_SHARE_READ);

    private static final Set<String> KNOWN = Set.of(
            RATE_CHAT, RATE_EMBEDDING, RATE_RETRIEVAL, RATE_KB_WRITE, RATE_WORKFLOW_RUN,
            RATE_UPLOAD, RATE_SHARE_READ, CONCURRENCY_RUN, CONCURRENCY_CHILD,
            CONCURRENCY_WORKFLOW, SUSPENDED_RUN, ALLOWANCE_SHARE_TURNS, ALLOWANCE_SHARE_TOKENS);

    private QuotaDimension() {
    }

    /** 限流桶名 → 配额维度；安全型 IP 桶（login/apply 等）不在配额体系内，返回 null。 */
    public static String rateDimensionOf(String bucket) {
        return bucket == null ? null : BUCKET_TO_DIMENSION.get(bucket);
    }

    public static boolean isKnown(String dimension) {
        return dimension != null && KNOWN.contains(dimension);
    }

    public static boolean isRate(String dimension) {
        return dimension != null && dimension.startsWith("rate.");
    }
}
