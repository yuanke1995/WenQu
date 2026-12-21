package com.wenqu.ai.service.websearch;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.service.retrieval.WebBodyExtractor;
import com.wenqu.ai.service.retrieval.WebPageFetcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;

/**
 * 网页正文抓取协作者：校验地址、扣配额、抓取并抽取正文，最后交格式化器编排输出。
 *
 * <p>从 {@link WebSearchTools} 拆出，收敛单方法复杂度与类耦合。
 *
 * @author yuanke
 */
final class WebFetchTool {

    private static final Logger LOG = LoggerFactory.getLogger(WebSearchTools.class);

    private final WebPageFetcher webPageFetcher;

    WebFetchTool(WebPageFetcher webPageFetcher) {
        this.webPageFetcher = webPageFetcher;
    }

    /** 一次抓取的结果：成功给 page，失败给 error（两者恰居其一）。 */
    private record FetchOutcome(WebPageFetcher.FetchResult page, String error) {}

    /** 显式传落点的版本（无引用体系的直接调用传 null） */
    String webFetch(String url, WebSearchTools.WebSearchSink sink) {
        if (url == null || url.isBlank()) {
            return "请提供要抓取的网页地址。";
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            return "网址格式不正确，请提供完整的 http/https 地址。";
        }
        if (!isHttpScheme(uri.getScheme())) {
            return "只支持 http/https 网页地址。";
        }
        if (sink != null && !sink.tryConsumeQuota()) {
            return "已达到本轮联网工具次数上限，不再抓取网页。请基于已有信息直接给出最终回答，"
                    + "并如实说明这部分内容未经过联网核实。";
        }
        return fetchAndFormat(uri, sink);
    }

    /** 抓取并抽取正文，组装引用后交格式化器输出。 */
    private String fetchAndFormat(URI uri, WebSearchTools.WebSearchSink sink) {
        FetchOutcome fetched = fetchPage(uri);
        if (fetched.error() != null) {
            return fetched.error();
        }
        WebPageFetcher.FetchResult page = fetched.page();
        String body = WebBodyExtractor.extract(page.bytes());
        if (body.isBlank()) {
            return "该网页没有可提取的正文（链接：" + page.uri() + "）。请如实说明，不要编造内容。";
        }
        String title = resolveTitle(page);
        String site = page.uri().getHost() == null ? "" : page.uri().getHost();
        String evidence = body.length() > 600 ? body.substring(0, 600) + "…" : body;
        WebSearchResult result = new WebSearchResult(title, page.uri().toString(), evidence, site, null, 0d, null);
        int ref = sink == null ? 0 : sink.register(result);
        return new WebSearchFormatter().formatFetch(title, page.uri().toString(), body, sink, ref);
    }

    /** 是否 http/https 协议。 */
    private static boolean isHttpScheme(String scheme) {
        return scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"));
    }

    /** 调抓取服务并捕获两类失败，转成面向模型的错误文案。 */
    private FetchOutcome fetchPage(URI uri) {
        try {
            return new FetchOutcome(webPageFetcher.fetchPage(uri), null);
        } catch (BizException e) {
            return new FetchOutcome(null,
                    "网页抓取失败：" + e.getMessage() + "（不要编造网页内容，可换一个网址重试）");
        } catch (RuntimeException e) {
            LOG.warn("[WEB-FETCH] 抓取失败 url={}: {}", uri, e.toString());
            return new FetchOutcome(null, "网页抓取失败："
                    + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())
                    + "（不要编造网页内容，可稍后重试）");
        }
    }

    /** 标题取页面 title，缺失回落主机名或"网页"。 */
    private String resolveTitle(WebPageFetcher.FetchResult page) {
        String title = webPageFetcher.pageTitle(page.bytes());
        if (!title.isBlank()) { return title; }
        return page.uri().getHost() == null ? "网页" : page.uri().getHost();
    }
}
