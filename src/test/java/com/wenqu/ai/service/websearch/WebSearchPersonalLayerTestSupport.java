package com.wenqu.ai.service.websearch;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.retrieval.RerankService;

/** {@link WebSearchPersonalLayerTest} 的配置桩、检索服务与重排桩辅助。 */
final class WebSearchPersonalLayerTestSupport {

    private static final Set<String> PERSONAL_ONLY = Set.of(
            "webSearch.provider", "webSearch.apiKey", "webSearch.model", "webSearch.maxResults",
            "webSearch.customMethod", "webSearch.customBody", "webSearch.customResultsPath",
            "webSearch.customTitlePath", "webSearch.customUrlPath", "webSearch.customSnippetPath",
            "webSearch.customPublishedPath");

    private WebSearchPersonalLayerTestSupport() {
    }

    static ConfigService stub(Map<String, String> platform) {
        return new ConfigService(null, null, null, null, null, null, null, null, null) {
            @Override
            public String get(String key) {
                Map<String, String> ov = currentUserOverrides();
                if (ov != null) {
                    String u = ov.get(key);
                    if (u != null && !u.isBlank()) {
                        return u;
                    }
                }
                if (PERSONAL_ONLY.contains(key)) {
                    return "";   // 个人专属键无全局层
                }
                String v = platform.get(key);
                return v == null ? "" : v;
            }

            @Override
            public boolean getBoolean(String key) {
                // 绕开真实 getOrDefaultParsed（其兜底链依赖未注入的 schema），按链值直接解析
                return Boolean.parseBoolean(get(key).trim());
            }

            @Override
            public Layer layerOf(String key) {
                // 运行时靠这一层区分「部署方配的平台内置地址」与「用户自己填的服务地址」
                Map<String, String> ov = currentUserOverrides();
                if (ov != null && ov.get(key) != null && !ov.get(key).isBlank()) {
                    return Layer.USER_OVERRIDE;
                }
                return platform.containsKey(key) ? Layer.PLATFORM_DB : Layer.CODE_DEFAULT;
            }
        };
    }

    static WebSearchService service(ConfigService cfg) {
        return new WebSearchService(cfg, List.of(new GenericSearchProvider(), new CustomSearchProvider(cfg)));
    }

    static WebSearchTools tools(ConfigService cfg, RerankService rerank) {
        return new WebSearchTools(service(cfg), cfg, rerank, null);
    }

    static RerankService noRerank() {
        return new RerankService(null, null) {
            @Override
            public String debugUnavailableReason(String modelRef) {
                return "test: 本轮不重排，走词面兜底";
            }
        };
    }

    static RerankService recordingRerank(AtomicReference<String> seenRef, AtomicBoolean usedTwoArg) {
        return new RerankService(null, null) {
            @Override
            public String debugUnavailableReason(String modelRef) {
                seenRef.set(modelRef);
                return null;   // 本轮可用，让调用方真的去跑重排
            }

            @Override
            public List<HybridRetrievalService.Hit> rankForced(
                    List<HybridRetrievalService.Hit> candidates,
                    String query, String modelRef) {
                return candidates;   // 不打分的桩：只要验证走了这条重载
            }

            @Override
            public List<HybridRetrievalService.Hit> rankForced(
                    List<HybridRetrievalService.Hit> candidates, String query) {
                usedTwoArg.set(true);
                return candidates;
            }
        };
    }

    static WebSearchTools.WebSearchSink sink(String question, String roundRerankModel) {
        return new WebSearchTools.WebSearchSink() {
            public boolean tryConsumeQuota() {
                return true;
            }

            public String question() {
                return question;
            }

            public int register(WebSearchResult r) {
                return 1;
            }

            public int register(WebSearchResult r, Double s) {
                return 1;
            }

            public void degrade(String c, String m) {
            }

            public String roundRerankModel() {
                return roundRerankModel;
            }
        };
    }
}
