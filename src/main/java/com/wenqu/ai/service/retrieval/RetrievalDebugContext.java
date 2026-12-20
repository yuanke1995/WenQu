package com.wenqu.ai.service.retrieval;

import com.wenqu.ai.service.HybridRetrievalService;
import com.wenqu.ai.service.RetrievalFilter;

import java.util.Collection;

/**
 * 检索调试上下文：解析后的查询、范围/过滤、追问改写结果与诊断容器，供检索/重排各阶段共享。
 *
 * @author yuanke
 */
public record RetrievalDebugContext(String query, Collection<String> kbIds, RetrievalFilter filter,
                                    HybridRetrievalService.RetrievalDiag diag,
                                    boolean rewriteApplied, String rewriteQuery) {
}
