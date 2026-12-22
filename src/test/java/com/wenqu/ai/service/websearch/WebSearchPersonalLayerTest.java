package com.wenqu.ai.service.websearch;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import com.wenqu.ai.agentx.WenquAgentxTools.TurnHooks;
import com.wenqu.ai.service.config.ConfigService;

/**
 * 联网搜索个人层口径：服务商/Key/模板是个人专属配置，必须满足三条——
 * <ol>
 *   <li>个人未设置 → 回落平台内置 SearXNG（generic，免费），不碰平台层存过的计费 Key；</li>
 *   <li>个人选了计费厂商但没填 Key → fail-loud 报个人设置引导，绝不借用平台 Key；</li>
 *   <li>个人全套配置（custom）在工具线程重放后按本人值生效。</li>
 * </ol>
 * ConfigService 用桩实现 resolveChain 的等价语义（USER_OVERRIDE ThreadLocal → personalOnly 空闸 → 平台表），
 * 真链的 ThreadLocal 交互（putUserOverrides/clearUserOverrides）走 ConfigService 实方法。
 */
class WebSearchPersonalLayerTest {

    static final AtomicReference<String> LAST_AUTH = new AtomicReference<>("");
    static final AtomicReference<String> LAST_BODY = new AtomicReference<>("");
    static final AtomicReference<String> LAST_QUERY = new AtomicReference<>("");

    /** 平台层存值（非 personalOnly 键的兜底）；personalOnly 键永不读这张表 */
    private Map<String, String> platform = new HashMap<>();

    @BeforeAll
    static void start() throws Exception {
        // 类级共享一个假端点：SearchHttp 的静态 HttpClient 有连接池，每个测试起停新端点会在
        // 端口重绑时拿到上一世的旧连接（ConnectException），共享端点就没这个污染
        WebSearchPersonalLayerTestServer.startServer();
    }

    @AfterAll
    static void stop() {
        WebSearchPersonalLayerTestServer.stopServer();
    }

    @BeforeEach
    void resetPlatform() {
        LAST_AUTH.set("");
        LAST_BODY.set("");
        LAST_QUERY.set("");
        platform = new HashMap<>();
        platform.put("tool.enabled", "true");
        platform.put("webSearch.enabled", "true");
        // USER_OVERRIDE 是 ConfigService 的 static ThreadLocal：上一测试残留的个人覆盖必须清掉，
        // 否则「个人未设置」用例会被前一个用例的 custom 配置污染
        new ConfigService(null, null, null, null, null, null, null, null, null).clearUserOverrides();
    }

    private String base() {
        return WebSearchPersonalLayerTestServer.base();
    }

    private WebSearchService service(ConfigService cfg) {
        return WebSearchPersonalLayerTestSupport.service(cfg);
    }

    private ConfigService stub() {
        return WebSearchPersonalLayerTestSupport.stub(platform);
    }

    @Test
    void unsetPersonalFallsBackToBuiltinSearxng() throws Exception {
        platform.put("webSearch.baseUrl", base());   // 平台内置 SearXNG 地址
        // 个人什么都没配 → generic 平台内置，免费搜索可用
        List<WebSearchResult> out = service(stub()).search("问渠", 3);
        assertThat(out).hasSize(1);
        assertThat(out.get(0).url()).isEqualTo("https://sx.example.com/1");
        // 平台层即便存过计费 Key，个人未设置时也绝不会被读到（personalOnly 无全局层）
        platform.put("webSearch.apiKey", "platform-secret-key");
        assertThat(service(stub()).search("问渠", 3)).hasSize(1);
    }

    @Test
    void genericIgnoresPersonalMaxResults() throws Exception {
        // 平台内置只选不改：个人若在计费服务商下设过 50 条，切回内置也必须按固定 10 条发请求
        platform.put("webSearch.baseUrl", base());
        ConfigService cfg = stub();
        cfg.putUserOverrides(Map.of("webSearch.maxResults", "50"));
        service(cfg).search("问渠", null);
        assertThat(LAST_QUERY.get()).contains("limit=10");
    }

    @Test
    void paidProviderWithoutPersonalKeyFailsLoudInsteadOfUsingPlatformKey() {
        platform.put("webSearch.apiKey", "platform-secret-key");
        ConfigService cfg = stub();
        cfg.putUserOverrides(Map.of("webSearch.provider", "bocha"));   // 个人选了计费厂商但没填自己的 Key
        assertThatThrownBy(() -> service(cfg).search("x", 1))
                .isInstanceOf(WebSearchException.class)
                .hasMessageContaining("个人设置")
                .hasMessageContaining("bocha");
    }

    @Test
    void personalCustomConfigWorksEndToEnd() throws Exception {
        // 个人选 custom + 自家厂商端点：请求须打到个人地址、带个人 Key、模板按个人值渲染
        platform.put("webSearch.baseUrl", base() + "/builtin");   // 平台内置地址——个人请求绝不应打到这
        WebSearchPersonalLayerTestServer.serveMine();
        ConfigService cfg = stub();
        cfg.putUserOverrides(Map.of(
                "webSearch.provider", "custom",
                "webSearch.apiKey", "sk-mine",
                "webSearch.baseUrl", base() + "/mine",
                "webSearch.customBody", "{\"search_query\":\"{{query}}\",\"count\":{{count}},\"model\":\"{{model}}\"}",
                "webSearch.customResultsPath", "search_result",
                "webSearch.customUrlPath", "link",
                "webSearch.model", "qwen-max"));
        List<WebSearchResult> out = service(cfg).search("问渠", 2);
        assertThat(out).hasSize(1);
        assertThat(out.get(0).url()).isEqualTo("https://mine.example.com/1");
        assertThat(LAST_AUTH.get()).isEqualTo("Bearer sk-mine");
        assertThat(LAST_BODY.get()).contains("\"search_query\":\"问渠\"").contains("qwen-max");
    }

    @Test
    void personalMaxResultsCapsHowManyResultsAreRequested() throws Exception {
        // 每次搜索条数交给个人设置：模型不传按个人值，传多了也不得超过个人值
        WebSearchPersonalLayerTestServer.serveMulti();
        ConfigService cfg = stub();
        cfg.putUserOverrides(Map.of(
                "webSearch.provider", "custom",
                "webSearch.baseUrl", base() + "/multi",
                "webSearch.customBody", "{\"query\":\"{{query}}\",\"count\":{{count}}}",
                "webSearch.customResultsPath", "results",
                "webSearch.maxResults", "2"));
        assertThat(service(cfg).search("问渠", null)).hasSize(2);
        assertThat(LAST_BODY.get()).contains("\"count\":2");
        assertThat(service(cfg).search("问渠", 5)).hasSize(2);
    }

    @Test
    void multiQueryCallMergesDedupesAndCapsAtOneLimit() throws Exception {
        // 一次调用带多个查询（DSH 的「一次调用扇出」口径）：按名次轮询合并、URL 去重、总条数按上限截断
        WebSearchPersonalLayerTestServer.serveMultiQuery();
        ConfigService cfg = stub();
        cfg.putUserOverrides(Map.of(
                "webSearch.provider", "custom",
                "webSearch.baseUrl", base() + "/multi-query",
                "webSearch.customBody", "{\"query\":\"{{query}}\",\"count\":{{count}}}",
                "webSearch.customResultsPath", "results",
                "webSearch.maxResults", "3"));
        WebSearchTools tools = WebSearchPersonalLayerTestSupport.tools(
                cfg, WebSearchPersonalLayerTestSupport.noRerank());

        String out = tools.webSearch(List.of("人工智能", "大模型", "人工智能"), 3,
                (WebSearchTools.WebSearchSink) null);

        assertThat(out).contains("人工智能进展").contains("人工智能发布").contains("大模型发布");
        // 同一 URL 在两个查询里都命中：只保留排名最靠前的那次（先出现的查询胜出）
        assertThat(out).doesNotContain("大模型进展");
        assertThat(out).contains("【片段1】").contains("【片段3】").doesNotContain("【片段4】");
    }

    @Test
    void toolThreadReplaysUserOverridesFromTurnHooks() {
        // 模拟框架弹性线程：请求线程上 ThreadLocal 为空，覆盖只能经 ToolContext 里的 TurnHooks 带过来。
        // 个人选 bocha 但没填 Key：重放生效 → fail-loud 报个人设置引导；不重放 → 静默回落 generic 平台内置
        platform.put("webSearch.baseUrl", base());
        ConfigService cfg = stub();
        WebSearchService svc = service(cfg);
        WebSearchTools tools = new WebSearchTools(svc, cfg, null, null);   // 缺 Key 在重排之前就 fail，rerank 不会触达

        String out = tools.webSearch(List.of("x"), 1, new ToolContext(Map.of(
                WebSearchTools.CTX_SINK, WebSearchPersonalLayerTestSupport.sink(null, null),
                WebSearchTools.CTX_HOOKS, new TurnHooks(null, "u1", null, null, null, null,
                        null, Map.of(), Map.of("webSearch.provider", "bocha"), null, null, null,
                        null, null))));
        assertThat(out).contains("个人设置").contains("bocha");
    }

    @Test
    void webSearchRerankUsesRoundModelFromSink() {
        // 回归：联网工具跑在弹性线程，检索调用结束时 rerank.model 线程覆盖已撤。
        // 必须用 sink 带过来的本轮收敛模型走 3 参 rankForced；走 2 参重载会恒定拿不到路由，
        // 库里绑了模型也报「未绑定重排模型」并退化成词面过滤。
        platform.put("webSearch.baseUrl", base());
        ConfigService cfg = stub();
        AtomicReference<String> seenRef = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean usedTwoArg = new java.util.concurrent.atomic.AtomicBoolean(false);
        WebSearchTools tools = WebSearchPersonalLayerTestSupport.tools(
                cfg, WebSearchPersonalLayerTestSupport.recordingRerank(seenRef, usedTwoArg));
        tools.webSearch(List.of("问渠"), 1,
                WebSearchPersonalLayerTestSupport.sink("问渠", "vendor:rerank-x"));
        assertThat(seenRef.get()).isEqualTo("vendor:rerank-x");
        assertThat(usedTwoArg.get()).as("联网搜索不得再用只认线程覆盖的 2 参重载").isFalse();
    }
}
