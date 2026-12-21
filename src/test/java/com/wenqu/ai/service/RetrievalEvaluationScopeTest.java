package com.wenqu.ai.service;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.eval.RetrievalEvalCatalogService;
import com.wenqu.ai.service.eval.RetrievalEvaluationService;
import com.wenqu.ai.service.knowledge.KbRetrievalParamService;
import com.wenqu.ai.service.retrieval.FollowUpQueryRewriter;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.retrieval.QuerySplitter;
import com.wenqu.ai.service.retrieval.RerankService;
import com.wenqu.ai.service.user.UserRoleService;
import com.wenqu.ai.service.eval.RetrievalEvalCatalogSupport;
import com.wenqu.ai.service.eval.RetrievalEvalEngine;

class RetrievalEvaluationScopeTest {

    @Test
    void runGroupPassesSingleKbScopeToBothSearchModes() {
        ScopeRecorder recorder = new ScopeRecorder();
        HybridRetrievalService retrievalService = recorder.retrievalService();
        ConfigService configService = new ConfigService(null, null, null, null, null, null, null, null, null);
        QuerySplitter querySplitter = new QuerySplitter(null) {
            @Override
            public List<String> split(String question) {
                return List.of("子问题");
            }
        };
        RerankService rerankService = new RerankService(configService, null);
        KbRetrievalParamService kbRetrievalParams = new KbRetrievalParamService(null, configService);
        RetrievalEvalCatalogSupport catalogSupport = new RetrievalEvalCatalogSupport(
                new RetrievalEvalCatalogService(null, null, null, null, null),
                proxy(KnowledgeMapper.class), proxy(AiDocumentMapper.class));
        RetrievalEvalEngine engine = new RetrievalEvalEngine(
                retrievalService, querySplitter, rerankService, kbRetrievalParams);
        RetrievalEvaluationService service = new RetrievalEvaluationService(
                catalogSupport, engine, null, null, null, null);

        RetrievalEvaluationService.EvalParams normal = new RetrievalEvaluationService.EvalParams(
                "normal", "normal", null, null, null, null, 5, null, null, null);
        RetrievalEvaluationService.EvalParams multi = new RetrievalEvaluationService.EvalParams(
                "multi", "multi", null, null, null, null, 5, null, null, null);
        List<RetrievalEvaluationService.EvalCase> cases = List.of(
                new RetrievalEvaluationService.EvalCase("c1", "普通问题", List.of("k1"), ""),
                new RetrievalEvaluationService.EvalCase("c2", "复杂问题", List.of("k2"), ""));

        service.runGroup(new RetrievalEvaluationService.GroupRunRequest(normal, cases, List.of(5),
                Set.of(), List.of(), null, null, List.of("kb_hr")));
        service.runGroup(new RetrievalEvaluationService.GroupRunRequest(multi, cases, List.of(5),
                Set.of(), List.of(), null, null, List.of("kb_hr")));

        assertEquals(List.of("普通问题", "复杂问题", "子问题", "子问题"), recorder.queries);
        recorder.scopedCalls.forEach(scope -> assertEquals(List.of("kb_hr"), List.copyOf(scope)));
    }

    @Test
    void scopedGenerationPrefersMessagesWithKnowledgeFromTargetKb() {
        // 最近 N 条里没有目标库引用时，生成逻辑必须扩大候选窗口再筛，而不是产出空评估集
        ScopedCatalogProbe probe = new ScopedCatalogProbe();
        Set<String> scoped = probe.messageIdsOfKbForTest(probe.messages, "kb_legal");

        assertEquals(Set.of("m2", "m4"), scoped);
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (target, method, args) -> defaultValue(method.getReturnType()));
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0D;
        if (type == List.class) return List.of();
        if (type == Set.class) return Set.of();
        return null;
    }

    private static class ScopeRecorder {
        private final List<String> queries = new ArrayList<>();
        private final List<java.util.Collection<String>> scopedCalls = new ArrayList<>();

        private HybridRetrievalService retrievalService() {
            return new HybridRetrievalService(null, null, null, null, null, null, null, null,
                    null, null, null, null, null, null, null) {
                @Override
                public List<HybridRetrievalService.Hit> search(String query,
                        HybridRetrievalService.RetrievalDiag diag, java.util.Collection<String> kbIds) {
                    queries.add(query);
                    scopedCalls.add(kbIds);
                    return List.of();
                }

                @Override
                public List<HybridRetrievalService.Hit> searchMulti(List<String> queries,
                        HybridRetrievalService.RetrievalDiag diag, java.util.Collection<String> kbIds) {
                    ScopeRecorder.this.queries.add(queries.get(0));
                    scopedCalls.add(kbIds);
                    return List.of();
                }
            };
        }
    }

    private static class ScopedCatalogProbe extends RetrievalEvalCatalogService {
        private final List<com.wenqu.ai.model.Message> messages = new ArrayList<>();

        private ScopedCatalogProbe() {
            super(null, null, null, null, null);
            messages.add(message("m1", "[{\"knowledgeId\":\"k1\"}]"));
            messages.add(message("m2", "[{\"knowledgeId\":\"k2\"}]"));
            messages.add(message("m3", "[{\"knowledgeId\":\"k3\"}]"));
            messages.add(message("m4", "[{\"knowledgeId\":\"k4\"}]"));
        }

        private static com.wenqu.ai.model.Message message(String id, String sources) {
            com.wenqu.ai.model.Message m = new com.wenqu.ai.model.Message();
            m.setId(id);
            m.setSources(sources);
            return m;
        }

        private Set<String> messageIdsOfKbForTest(List<com.wenqu.ai.model.Message> input, String kbId) {
            return messageIdsOfKb(input, kbId);
        }

        @Override
        protected Set<String> knowledgeIdsOfKb(Set<String> knowledgeIds, String kbId) {
            if ("kb_legal".equals(kbId)) return Set.of("k2", "k4");
            return new HashSet<>();
        }
    }
}
