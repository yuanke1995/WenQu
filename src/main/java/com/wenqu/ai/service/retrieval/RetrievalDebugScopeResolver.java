package com.wenqu.ai.service.retrieval;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.service.AgentService;
import com.wenqu.ai.service.FollowUpQueryRewriter;
import com.wenqu.ai.service.RetrievalFilter;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.service.KeywordExtractor;
import com.wenqu.ai.service.QuerySplitter;
import com.wenqu.ai.agent.context.RetrievalScopeService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.service.HybridRetrievalService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 检索调试的范围解析：构造诊断容器、按智能体复现资料范围与文档条件、抽关键词、
 * 可选真实跑一次追问改写；并把 keywordTerms/rewrite/agentId 回填到响应 Map。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class RetrievalDebugScopeResolver {

    private final QuerySplitter querySplitter;
    private final KeywordExtractor keywordExtractor;
    private final AgentService agentService;
    private final RetrievalScopeService retrievalScopeService;
    private final FollowUpQueryRewriter queryRewriter;
    private final SessionService sessionService;

    /** 解析智能体范围（显式 filter 优先）并按 sessionId 可选执行追问改写。 */
    public RetrievalDebugContext resolve(RetrievalDebugRequest req, Map<String, Object> result) {
        HybridRetrievalService.RetrievalDiag diag = new HybridRetrievalService.RetrievalDiag();
        diag.subQueries(querySplitter.analyze(req.question()).queries());
        Collection<String> kbIds = req.kbIds();
        RetrievalFilter filter = req.filter();
        if (req.agentId() != null) {
            var agent = agentService.findReadable(req.agentId());
            if (agent == null) {
                throw new BizException("智能体不存在或不可见");
            }
            var scope = retrievalScopeService.resolve(agent, RequestUser.uid(), false, null);
            if (!req.hasFilterKey() && scope.filter() != null) {
                filter = scope.filter();
            }
            if (kbIds == null && scope.kbIds() != null) {
                kbIds = scope.kbIds();
            }
            result.put("agentId", req.agentId());
        }
        result.put("keywordTerms", keywordExtractor.extract(req.question()));
        boolean rewriteApplied = false;
        String rewriteQuery = null;
        if (req.sessionId() != null) {
            RewriteState rewrite = applyRewrite(req, result);
            rewriteApplied = rewrite.applied();
            rewriteQuery = rewrite.query();
        }
        return new RetrievalDebugContext(req.question(), kbIds, filter, diag, rewriteApplied, rewriteQuery);
    }

    /** 追问改写结果摘要：applied + 改写后的查询词。 */
    private record RewriteState(boolean applied, String query) {
    }

    /** 给 sessionId 就按最近 3 轮历史真实跑一次改写，并把 rewrite 诊断回填响应 Map。 */
    private RewriteState applyRewrite(RetrievalDebugRequest req, Map<String, Object> result) {
        List<Map<String, Object>> history = sessionService.getRecentHistory(req.sessionId(), 3);
        var rewrite = queryRewriter.rewrite(new FollowUpQueryRewriter.RewriteRequest(req.modelRef(),
                req.question(), req.question(), history, RequestUser.uid(), req.sessionId()));
        Map<String, Object> rw = new LinkedHashMap<>();
        rw.put("applied", rewrite.applied());
        rw.put("original", req.question());
        rw.put("query", rewrite.query());
        rw.put("skipReason", rewrite.skipReason());
        rw.put("elapsedMs", rewrite.elapsedMs());
        result.put("rewrite", rw);
        return new RewriteState(rewrite.applied(), rewrite.query());
    }
}
