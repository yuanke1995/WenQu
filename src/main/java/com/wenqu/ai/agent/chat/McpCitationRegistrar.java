package com.wenqu.ai.agent.chat;

import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.retrieval.RerankService;
import com.wenqu.ai.service.websearch.WebSearchService;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MCP 工具结果引用注册协作者：扫描结果文本里的 http(s) URL 逐个注册来源
 * （origin=MCP，与 TOOL/WEB 共用同一编号空间），返回追加了引用来源清单的文本。
 *
 * <p>从 {@link TurnSourceRegistry} 拆出，收敛单类复杂度；引用编号、去重表与配额仍由本轮引用池持有。
 *
 * @author yuanke
 */
final class McpCitationRegistrar {

    /** 结果文本里的 http(s) 链接（MCP 结果常是 JSON 转义文本，换行为字面 \n 序列——字符类显式排除反斜杠，防 URL 粘上后续正文） */
    private static final Pattern MCP_URL_PATTERN = Pattern.compile("https?://[^\\s\"'<>\\\\]+");

    private final ConfigService configService;
    private final RerankService rerankService;
    private final TurnSourceRegistry registry;

    McpCitationRegistrar(ConfigService configService, RerankService rerankService,
                         TurnSourceRegistry registry) {
        this.configService = configService;
        this.rerankService = rerankService;
        this.registry = registry;
    }

    /**
     * MCP 工具结果注册引用来源：扫描结果文本里的 http(s) URL 逐个注册（origin=MCP，与
     * TOOL/WEB 共用同一编号空间；归一化 URL 复用 webRefByUrl 去重——联网与 MCP 拿到同一
     * 网页合并同号）。返回在原结果后追加「引用来源清单」的文本，模型据此在正文标注 [N]；
     * 无 URL / 超上限时原样返回（纯文本结果不伪造来源，模型强编的 [N] 由终态越界校验剔除）。
     * 约定：只有结果文本显式给出 URL 的内容才可溯源——这是通用 MCP 工具唯一稳定的来源标识
     * （如 Context7 文档片段的「Source: https://…」行）。
     */
    String registerMcpCitations(String toolName, String result) {
        if (result == null || result.isBlank()){ return result; }
        // MCP 结果常是 JSON 转义文本（换行为字面 \n 两字符序列）：先还原成真实空白再做
        // URL/标题/摘要提取——否则摘要把 "\n\n\n" 原样带进引用弹窗、标题按行切分失效（title 全空）。
        // 只用于提取；返回给模型的仍是原结果（转义文本可能含代码示例里的合法 \n，还原会改坏样例）。
        int perAnswerCap = configService.getInt("tool.mcpCiteMaxRefs", 10);
        String text = result.replace("\\n", "\n").replace("\\r", "\n").replace("\\t", " ");
        CitationScan scan = new CitationScan();
        scanUrls(text, scan);
        if (scan.fresh.isEmpty() && scan.footnotes.isEmpty()){ return result; }
        // 批量重排：给每条片段一个对用户问题的真实相关度（重排分 0~1，与库内来源同域透出）——
        // 否则 MCP 来源无分数（WEB 的分来自搜索引擎，MCP 没有现成分）。不可用/失败时无分注册
        // （前端不显示分数行），不阻塞引用注册本身。rankForced 返回按分排序，用 content 映射回候选。
        Map<String, Double> scoreBySnippet = rankFresh(scan.fresh);
        List<String> footnotes = new ArrayList<>(scan.footnotes);
        registerFresh(scan.fresh, scoreBySnippet, perAnswerCap, footnotes);
        if (footnotes.isEmpty()){ return result; }
        registry.logMcpRegistered(toolName, footnotes.size());
        return result + "\n\n" + CitationConvention.mcp(String.join("；", footnotes));
    }

    /** 扫描文本里的 URL：已注册（webRefByUrl 命中）的直接出脚注，其余进待注册列表（最多 3 条新来源）。 */
    private void scanUrls(String text, CitationScan scan) {
        Matcher um = MCP_URL_PATTERN.matcher(text);
        while (um.find() && scan.fresh.size() < 3) {
            String url = trimUrlTail(um.group());
            if (url.length() < 12 || !scan.seenRaw.add(url)){ continue; }
            String key = WebSearchService.normalizeUrl(url);
            String title = mcpTitleNear(text, um.start(), um.end(), url);
            String snippet = mcpSnippetAfter(text, um.end());
            Integer existing;
            synchronized (registry.sources) { existing = registry.webRefByUrl.get(key); }
            if (existing != null) {
                scan.footnotes.add("[" + existing + "] " + title + "（" + mcpHostOf(url) + "）");
                continue;
            }
            scan.fresh.add(new String[]{url, title, snippet});
        }
    }

    /** 给待注册片段批量重排：content → 重排分（不可用/失败时为空表，按无分注册）。 */
    private Map<String, Double> rankFresh(List<String[]> fresh) {
        Map<String, Double> scoreBySnippet = new HashMap<>();
        if (fresh.isEmpty()){ return scoreBySnippet; }
        List<HybridRetrievalService.Hit> toRank = new ArrayList<>();
        for (String[] f : fresh) {
            toRank.add(new HybridRetrievalService.Hit(null, "", f[1], f[2],
                    List.of(), 0d, null, null, null, null));
        }
        for (HybridRetrievalService.Hit h : rerankService.rankForced(
                toRank, registry.question(), registry.roundRerankModel())) {
            if (h.rerankScore() != null){ scoreBySnippet.put(h.content(), h.rerankScore()); }
        }
        return scoreBySnippet;
    }

    /** 逐条注册新来源并追加脚注；配额用尽即停（后续 URL 不再注册）。 */
    private void registerFresh(List<String[]> fresh, Map<String, Double> scoreBySnippet,
                               int perAnswerCap, List<String> footnotes) {
        for (String[] f : fresh) {
            if (registry.mcpCiteCount.incrementAndGet() > perAnswerCap) {
                registry.mcpCiteCount.decrementAndGet();
                break; // 本轮配额用尽：后续 URL 不再注册
            }
            String key = WebSearchService.normalizeUrl(f[0]);
            Double score = scoreBySnippet.get(f[2]);
            int ref = mintOrReuseCitation(f, key, score);
            footnotes.add("[" + ref + "] " + f[1] + "（" + mcpHostOf(f[0]) + "）");
        }
    }

    /** 在同一把 sources 锁内取已有编号或新建 MCP 来源，返回引用编号。 */
    private int mintOrReuseCitation(String[] f, String key, Double score) {
        synchronized (registry.sources) {
            Integer existing = registry.webRefByUrl.get(key); // 双检（重排耗时窗口内可能并发注册同源）
            if (existing != null) {
                return existing; // 同一来源（含联网搜索已注册的）复用原编号
            }
            int ref = registry.sources.size() + 1;
            Map<String, Object> src = new LinkedHashMap<>();
            src.put("ref", ref);
            src.put("origin", "MCP");
            src.put("url", f[0]);
            src.put("siteName", mcpHostOf(f[0]));
            src.put("title", f[1]);
            // snippet 即引用自检的证据（citationConsistencyCheck 取 sources[n-1].snippet）
            src.put("snippet", f[2]);
            if (score != null) {
                src.put("rerankScore", Math.round(score * 1000) / 1000.0);
            }
            registry.sources.add(src);
            registry.webRefByUrl.put(key, ref);
            return ref;
        }
    }

    /** 剔除 URL 匹配尾部粘连的标点/括号/引号（markdown 链接与句尾标点会粘进 \S+ 匹配） */
    private static String trimUrlTail(String raw) {
        String u = raw;
        while (!u.isEmpty() && "\"',<>)\\]}.;:!?".indexOf(u.charAt(u.length() - 1)) >= 0) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }

    /**
     * 标题三级兜底：① URL 前方最近的「# …」标题行（Context7 片段的章节标题）；
     * ② URL 后首行正文（片段第一句——并非所有片段的 Source: 行前都有邻近标题）；
     * ③ URL 路径尾段（openai-chat.html → "Openai chat"）。保证每个来源都有名称可显示。
     */
    private static String mcpTitleNear(String text, int start, int end, String url) {
        String before = text.substring(Math.max(0, start - 300), start);
        for (String raw : before.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("#")) {
                String t = line.replaceFirst("^#+\\s*", "").trim();
                if (!t.isEmpty()){ return capMcpTitle(t); }
            }
        }
        for (String raw : text.substring(Math.min(text.length(), end)).split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("---") || line.startsWith("![")){ continue; }
            return capMcpTitle(line);
        }
        return mcpSlugOf(url);
    }

    /** 标题截 80 字符（回退到词边界），避免截半个词 */
    private static String capMcpTitle(String t) {
        if (t.length() <= 80){ return t; }
        int cut = t.lastIndexOf(' ', 80);
        return (cut > 40 ? t.substring(0, cut) : t.substring(0, 80)) + "…";
    }

    /** URL 路径尾段转可读名：openai-chat.html → "Openai chat" */
    private static String mcpSlugOf(String url) {
        String u = url.split("\\?")[0];
        int slash = u.lastIndexOf('/');
        String seg = slash >= 0 ? u.substring(slash + 1) : u;
        int dot = seg.lastIndexOf('.');
        if (dot > 0){ seg = seg.substring(0, dot); }
        seg = seg.replace('-', ' ').replace('_', ' ').trim();
        return seg.isEmpty() ? "" : Character.toUpperCase(seg.charAt(0)) + seg.substring(1);
    }

    /** 摘要取 URL 之后的一段正文（折叠空白），供引用弹窗与引用自检当证据 */
    private static String mcpSnippetAfter(String text, int pos) {
        String rest = text.substring(Math.min(text.length(), pos));
        rest = rest.replaceAll("\\s+", " ").trim();
        return rest.length() > 200 ? rest.substring(0, 200) + "…" : rest;
    }

    /** 主机名（去 www.）；解析失败回落原串前 40 字符 */
    private static String mcpHostOf(String url) {
        try {
            String host = URI.create(url.trim()).getHost();
            if (host == null){ return url.length() > 40 ? url.substring(0, 40) : url; }
            return host.startsWith("www.") ? host.substring(4) : host;
        } catch (Exception e) {
            return url.length() > 40 ? url.substring(0, 40) : url;
        }
    }

    /** 一次 URL 扫描的中间状态：新来源候选、已有来源脚注与原始 URL 去重集。 */
    private static final class CitationScan {
        private final List<String[]> fresh = new ArrayList<>();
        private final List<String> footnotes = new ArrayList<>();
        private final Set<String> seenRaw = new HashSet<>();
    }
}
