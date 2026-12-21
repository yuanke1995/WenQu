package com.wenqu.ai.service.websearch;

import com.wenqu.ai.agent.chat.CitationConvention;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.util.UntrustedContent;

import java.util.List;

/**
 * 联网搜索/抓取结果的文本编排协作者：把保留结果拼成模型可见的回答片段
 * （含引用编号、信封与截断说明）。
 *
 * <p>从 {@link WebSearchTools} 拆出，收敛单方法复杂度与类耦合。
 *
 * @author yuanke
 */
final class WebSearchFormatter {

    /** 未列为引用的剩余结果统计（过滤/上限/忽略查询/失败查询）。 */
    record RemainderStats(int filtered, int droppedByLimit, int ignored, List<String> failed) {
    }

    /** 把过门后的结果拼成模型可见文本。 */
    String format(List<WebSearchResult> kept, boolean lowConfidence, RemainderStats remainders,
                  WebSearchTools.WebSearchSink sink) {
        int snippetChars = ConfigDefaults.WEB_SEARCH_SNIPPET_CHARS;
        StringBuilder sb = new StringBuilder();
        // 联网摘要与知识库正文同为不可信数据：信封+数据声明与检索工具同口径（防网页内容埋指令）
        sb.append(UntrustedContent.DATA_RULE).append("\n\n");
        if (lowConfidence) {
            sb.append("（低置信度：以下仅 1 条最相关网页结果，可能不足以回答问题；请如实说明不足，不要臆测。）\n\n");
        }
        int seq = 0;
        for (WebSearchResult r : kept) {
            seq++;
            appendResult(sb, r, seq, snippetChars, sink);
        }
        appendRemainders(sb, remainders, sink);
        if (sink != null) {
            sb.append(CitationConvention.webSearch());
        }
        return sb.toString().trim();
    }

    /** 单条结果：引用编号 + 标题/站点/发布/摘要/链接。 */
    private void appendResult(StringBuilder sb, WebSearchResult r, int seq, int snippetChars,
                              WebSearchTools.WebSearchSink sink) {
        if (sink != null) {
            sb.append("【引用").append(sink.register(r, r.rerankScore())).append("】");
        } else {
            sb.append("【片段").append(seq).append("】");
        }
        sb.append("标题：")
            .append(UntrustedContent.sanitize(r.title() == null ? "" : r.title())).append("\n");
        if (r.siteName() != null && !r.siteName().isBlank()) {
            sb.append("站点：").append(UntrustedContent.sanitize(r.siteName())).append("\n");
        }
        if (r.publishedAt() != null && !r.publishedAt().isBlank()) {
            sb.append("发布：").append(UntrustedContent.sanitize(r.publishedAt())).append("\n");
        }
        String snippet = UntrustedContent.sanitize(r.snippet() == null ? "" : r.snippet());
        if (snippet.length() > snippetChars){ snippet = snippet.substring(0, snippetChars) + "…（已截断）"; }
        // 摘要套信封（source=链接）：网页内容是注入防护里最不可信的一档
        sb.append("摘要：\n").append(UntrustedContent.envelope(r.url(), snippet)).append("\n");
        sb.append("链接：").append(r.url()).append("\n\n");
    }

    /** 过滤/上限/忽略查询/失败查询的尾部说明，并在需要时挂本轮降级提示。 */
    private void appendRemainders(StringBuilder sb, RemainderStats remainders,
                                  WebSearchTools.WebSearchSink sink) {
        int filtered = remainders.filtered();
        int droppedByLimit = remainders.droppedByLimit();
        int ignored = remainders.ignored();
        List<String> failed = remainders.failed();
        if (filtered > 0) {
            sb.append("（另有 ").append(filtered).append(" 条搜索结果与问题相关度不足，未列为引用，不要使用。）\n\n");
        }
        if (droppedByLimit > 0) {
            sb.append("（另有 ").append(droppedByLimit)
                    .append(" 条结果因单次条数上限未列出，可缩小查询范围后再搜。）\n\n");
        }
        if (ignored > 0) {
            sb.append("（单次最多 ").append(WebSearchTools.MAX_QUERIES_PER_CALL).append(" 个查询，已忽略 ")
                    .append(ignored).append(" 个；如仍需可再调用一次。）\n\n");
        }
        if (!failed.isEmpty()) {
            String note = "另有 " + failed.size() + " 个查询未搜成：" + String.join("；", failed);
            if (sink != null){ sink.degrade("webSearchPartial", note); }
            sb.append("（").append(note).append("）\n\n");
        }
    }

    /** 抓取结果拼成模型可见文本（含引用编号）。 */
    String formatFetch(String title, String link, String body, WebSearchTools.WebSearchSink sink, int ref) {
        StringBuilder sb = new StringBuilder();
        sb.append(UntrustedContent.DATA_RULE).append("\n\n");
        sb.append(sink == null ? "【网页正文】\n" : "【引用" + ref + "】\n");
        sb.append("标题：").append(UntrustedContent.sanitize(title)).append("\n");
        sb.append("链接：").append(link).append("\n");
        sb.append("正文：\n").append(UntrustedContent.envelope(link, body)).append('\n');
        if (sink != null){ sb.append(CitationConvention.webSearch()); }
        return sb.toString().trim();
    }
}
