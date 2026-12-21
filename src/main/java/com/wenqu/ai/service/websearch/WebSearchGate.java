package com.wenqu.ai.service.websearch;

import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.retrieval.RerankService;
import com.wenqu.ai.service.retrieval.RetrievalGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 联网搜索结果的相关度门协作者：按本轮问题重排，低于阈值的结果不注册、不列给模型；
 * 重排不可用时按词面重叠下限兜底。
 *
 * <p>从 {@link WebSearchTools} 拆出，收敛单方法复杂度与类耦合。
 *
 * @author yuanke
 */
final class WebSearchGate {

    private static final Logger LOG = LoggerFactory.getLogger(WebSearchTools.class);

    private final ConfigService configService;
    private final RerankService rerankService;

    WebSearchGate(ConfigService configService, RerankService rerankService) {
        this.configService = configService;
        this.rerankService = rerankService;
    }

    /** 过门结果：保留的结果、被滤掉条数、是否走了 top-1 低置信保底。 */
    record Outcome(List<WebSearchResult> kept, int filtered, boolean lowConfidence) {}

    /**
     * 相关度门：按本轮问题重排，低于 retrieval.minContextScore 的结果不注册、不列给模型。
     * 判据优先取 sink 上的本轮问题（多轮指代消解后的检索查询，与主管线判相关同口径），
     * 取不到（非流式直调）退化为本次的查询（多个时拼接）。重排实际没跑成（不可用/请求失败）时不过门、
     * 全量保留并挂降级——宁可让用户看见"没过滤"，也不把一次瞬时故障演变成"什么都搜不到"。
     */
    Outcome apply(List<WebSearchResult> results, List<String> planQueries, WebSearchTools.WebSearchSink sink) {
        String gateQuery = sink != null ? sink.question() : null;
        if (gateQuery == null || gateQuery.isBlank()){ gateQuery = String.join(" ", planQueries); }
        String roundModel = sink != null ? sink.roundRerankModel() : null;
        String unavailable = rerankService.debugUnavailableReason(roundModel);
        Map<String, Double> scoreBySnippet = unavailable == null
                ? rankByQuery(results, gateQuery, roundModel) : Map.of();
        if (!scoreBySnippet.isEmpty()) {
            return applyRerankGate(results, scoreBySnippet);
        }
        return applyLexicalFallback(results, gateQuery, unavailable, roundModel, sink);
    }

    /** 重排有分结果过绝对门；全灭时按与库内检索同一套策略保底 top-1。 */
    private Outcome applyRerankGate(List<WebSearchResult> results, Map<String, Double> scoreBySnippet) {
        double minGate = configService.getDouble("retrieval.minContextScore",
                ConfigDefaults.RETRIEVAL_MIN_CONTEXT_SCORE);
        List<WebSearchResult> kept = new ArrayList<>();
        int filtered = 0;
        for (WebSearchResult r : results) {
            Double rr = scoreBySnippet.get(r.snippet());
            if (rr != null && minGate > 0 && rr >= minGate) {
                kept.add(new WebSearchResult(r.title(), r.url(), r.snippet(), r.siteName(),
                        r.publishedAt(), r.score(), rr));
            } else {
                filtered++;
                LOG.debug("[WEB-SEARCH] 相关度不足不过门：{}（rerank={}）", r.title(), rr);
            }
        }
        // 全灭时按与库内检索同一套策略保底 top-1（只留 1 条并显形低置信），
        // 否则一次绝对门误杀会让「其实有一条沾边」的搜索变成「没搜到」
        // 检索门四键已整体下放知识库（V13），联网来源无库归属——直接按内置策略常量判定，
        // 不再读已退役的全局槽位（缺行时 get 返回空串会把 top-1 保底静默关掉）
        if (kept.isEmpty() && RetrievalGate.top1Enabled(ConfigDefaults.RETRIEVAL_LOW_CONFIDENCE_POLICY)) {
            return top1Fallback(results, scoreBySnippet, filtered);
        }
        return new Outcome(kept, filtered, false);
    }

    /** 绝对门全灭时的 top-1 保底：按 retrieval.top1Floor 取最相关一条并显形低置信。 */
    private Outcome top1Fallback(List<WebSearchResult> results, Map<String, Double> scoreBySnippet,
                                 int filteredBefore) {
        double floor = configService.getDouble("retrieval.top1Floor", ConfigDefaults.RETRIEVAL_TOP1_FLOOR);
        WebSearchResult best = null;
        Double bestScore = null;
        for (WebSearchResult r : results) {
            Double rr = scoreBySnippet.get(r.snippet());
            if (rr == null || rr < floor){ continue; }
            if (bestScore == null || rr > bestScore) {
                best = r;
                bestScore = rr;
            }
        }
        if (best == null) { return new Outcome(List.of(), filteredBefore, false); }
        LOG.info("[WEB-SEARCH] 相关度全灭，按 top-1 保底保留：{}（rerank={}）", best.title(), bestScore);
        List<WebSearchResult> kept = List.of(new WebSearchResult(best.title(), best.url(), best.snippet(),
                best.siteName(), best.publishedAt(), best.score(), bestScore));
        return new Outcome(kept, results.size() - 1, true);
    }

    /** 重排没跑成时按词面重叠下限过滤，并在本该重排却失败时挂降级提示。 */
    private Outcome applyLexicalFallback(List<WebSearchResult> results, String gateQuery,
                                         String unavailable, String roundModel, WebSearchTools.WebSearchSink sink) {
        // 重排没跑成（服务不可用，或这批一条都没拿到分）。此时原样发出去等于把引擎返回的
        // 首页/机场页当资料——法律这类场景「搜到垃圾」比「搜不到」更危险，所以按词面下限
        // 先剔掉明显不沾边的；下限写 0 = 退回旧行为（整批发出 + 一句没过滤）。
        // 「本轮没绑重排模型」是设计上的正常态（选了才重排），不是故障——只有本该重排却
        // 没跑成才报，否则每次纯联网问答都挂一条「重排不可用」，会把真正的服务故障淹没掉。
        // 与知识库检索工具（KnowledgeRetrievalTool）的登记口径一致。
        double floor = ConfigDefaults.WEB_SEARCH_FALLBACK_MIN_OVERLAP;
        boolean boundButFailed = roundModel != null && !roundModel.isBlank();
        logFallback(unavailable, floor, boundButFailed);
        if (floor > 0) {
            List<WebSearchResult> pass = new ArrayList<>();
            int filtered = 0;
            for (WebSearchResult r : results) {
                if (lexicalOverlap(gateQuery, r.title(), r.snippet()) >= floor){ pass.add(r); }
                else { filtered++; }
            }
            if (sink != null && boundButFailed) {
                sink.degrade("webSearchLexicalOnly", "重排不可用，本轮按关键词匹配过滤（不是语义相关度），"
                        + "已滤掉 " + filtered + " 条与问题不沾边的结果");
            }
            return new Outcome(pass, filtered, false);
        }
        if (sink != null && boundButFailed) {
            sink.degrade("webSearchUnfiltered", "重排不可用，联网搜索结果未经相关性过滤，可能包含不相关来源");
        }
        return new Outcome(results, 0, false);
    }

    /** 重排不可用的日志：绑定模型却失败才 warn，未绑定按设计内口径 info。 */
    private static void logFallback(String unavailable, double floor, boolean boundButFailed) {
        if (boundButFailed) {
            LOG.warn("[WEB-SEARCH] 重排不可用（{}），本轮改用词面下限 {}",
                    unavailable == null ? "这批结果没有返回重排分" : unavailable, floor);
        } else {
            LOG.info("[WEB-SEARCH] 本轮未绑定重排模型，按词面下限 {} 过滤（设计内口径，非故障）", floor);
        }
    }

    /**
     * 按本轮问题重排这批结果，返回「片段 → 相关度分」；重排实际没跑成时返回空表（调用方按兜底走）。
     * <p>模型引用必须显式传本轮收敛结果：联网工具跑在弹性线程上，检索工具调用结束时
     * {@code rerank.model} 的线程覆盖已撤，两参 {@code rankForced} 会拿不到路由而把
     * 「库里绑了模型」误判成「未绑定」，语义重排永远不生效。
     */
    private Map<String, Double> rankByQuery(List<WebSearchResult> results, String gateQuery, String modelRef) {
        List<HybridRetrievalService.Hit> toRank = new ArrayList<>();
        for (WebSearchResult r : results) {
            toRank.add(new HybridRetrievalService.Hit(null, "", r.title(), r.snippet(),
                    List.of(), 0d, null, null, null, null));
        }
        Map<String, Double> scoreBySnippet = new HashMap<>();
        for (HybridRetrievalService.Hit h : rerankService.rankForced(toRank, gateQuery, modelRef)) {
            if (h.rerankScore() != null){ scoreBySnippet.put(h.content(), h.rerankScore()); }
        }
        return scoreBySnippet;
    }

    /**
     * 词面重叠度（0~1）：问题里的词有多少出现在标题+摘要里。
     * <p>中文按<b>二元字组</b>——单字太泛（「法」「条」「题」几乎无处不在），整句又要求逐字一致；
     * 英文与数字按词，忽略标点与空白。
     * <p>它<b>不是</b>语义判断，只能剔掉明显不沾边的，所以只在重排没跑成时上场；也别拿搜索结果自带的
     * {@code score} 当相关性——那是位置衰减（1.0/0.5/0.333），毫无相关性含义。
     */
    static double lexicalOverlap(String query, String title, String snippet) {
        Set<String> q = new LinkedHashSet<>();
        collect(query, q);
        if (q.isEmpty()){ return 1d; }// 问题拆不出可比对的词：不裁，交回原口径// 问题拆不出可比对的词：不裁，交回原口径
        Set<String> d = new HashSet<>();
        collect(title, d);
        collect(snippet, d);
        int hit = 0;
        for (String g : q) {
            if (d.contains(g)){ hit++; }
        }
        return (double) hit / q.size();
    }

    /** 切词面：汉字串按相邻二元组，字母数字串按整词，其余字符是分隔符。 */
    private static void collect(String text, Set<String> out) {
        if (text == null){ return; }
        StringBuilder word = new StringBuilder();
        char prevHan = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isHan(c)) {
                if (word.length() > 0) {
                    out.add(word.toString());
                    word.setLength(0);
                }
                if (prevHan != 0){ out.add("" + prevHan + c); }
                prevHan = c;
            } else if (Character.isLetterOrDigit(c)) {
                prevHan = 0;
                word.append(Character.toLowerCase(c));
            } else {
                if (word.length() > 0) {
                    out.add(word.toString());
                    word.setLength(0);
                }
                prevHan = 0;
            }
        }
        if (word.length() > 0){ out.add(word.toString()); }
    }

    /** 基本汉字区就够：判据要比对的是中文网页标题与摘要，日文假名那类不参与。 */
    private static boolean isHan(char c) {
        return c >= 0x4E00 && c <= 0x9FFF;
    }
}
