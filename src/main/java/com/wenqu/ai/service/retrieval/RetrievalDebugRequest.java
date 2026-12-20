package com.wenqu.ai.service.retrieval;

import com.wenqu.ai.service.RetrievalFilter;

import java.util.Collection;

/**
 * 检索调试请求解析后的原始入参（question 必填；其余可选）。
 * hasFilterKey 记录请求体是否显式带了 filter 键——显式空/非法 filter 优先于智能体配置。
 *
 * @author yuanke
 */
public record RetrievalDebugRequest(String question, Collection<String> kbIds, RetrievalFilter filter,
                                    boolean hasFilterKey, String agentId, String sessionId, String modelRef) {
}
