package com.wenqu.ai.agent.chat;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.run.RunLiveControl;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.retrieval.ImageUrlSigner;
import com.wenqu.ai.service.retrieval.RerankService;
import com.wenqu.ai.service.document.SourceTypeResolver;
import com.wenqu.ai.service.knowledge.KbRetrievalParamService;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool;
import com.wenqu.ai.service.websearch.WebSearchResult;
import com.wenqu.ai.service.websearch.WebSearchService;
import com.wenqu.ai.service.websearch.WebSearchTools;
import lombok.extern.slf4j.Slf4j;

/**
 * 本轮的<b>引用池</b>：一条编号空间（[1..N]）+ 与之绑定的来源清单、图片编号与注册入口。
 *
 * <p><b>为什么这一族必须是一个对象而不是一袋字段</b>：库内命中、精确检索工具的结果、联网搜索结果、
 * MCP 结果文本里的链接、被咨询子智能体交回的资料——<b>五路来源共用同一个编号空间</b>。前端角标按 ref
 * 直接索引 sources，另起一套编号必然错位；引用自检也因此只能整体校验这一份清单。既然编号、去重键、
 * 图片编号体系三者必须原子地一起变（{@code synchronized (sources)} 就是这条不变量的实现），
 * 它们的所有者就该只有一个。
 *
 * <p>三条口径：
 * <ul>
 *   <li><b>同块/同源不重复占号</b>：库内按 knowledgeId 判重，联网与 MCP 按归一化 URL 判重
 *       （{@link #webRefByUrl}），于是联网搜过的网页被 MCP 再拿到时是同一个角标；</li>
 *   <li>图片编号是<b>全局一张图一个号</b>，且必须与 {@code imgIndex}/{@code imgDescIndex} 连续，
 *       有新增要重发<b>全量</b> image 事件（前端 onImage 是整体替换）；</li>
 *   <li>只有结果文本<b>显式给出 URL</b> 的 MCP 内容才可溯源——伪造来源比没有来源更糟。</li>
 * </ul>
 *
 * <p>{@link WebSearchTools.WebSearchSink} 由本类实现：
 * 工具经 {@code ToolContext} 拿到的是"本轮的引用注册器/配额计"，不是整个状态袋。
 * <p>池只吃配置/重排/图片签名三件无状态服务加一个投递出口，
 * 不借本轮状态袋拿运行时动作——方向保持池→运行时单向。
 *
 * @author yuanke
 */
@Slf4j
public final class TurnSourceRegistry implements WebSearchTools.WebSearchSink {

    private final ConfigService configService;
    private final RerankService rerankService;
    private final KbRetrievalParamService kbRetrievalParams;
    private final ImageUrlSigner imageUrlSigner;
    private final SourceTypeResolver sourceTypeResolver;
    /** 投递与降级登记的出口（刀 5a：池不再借本轮状态袋的 Deps 拿运行时动作，方向仍然是池→运行时单向） */
    private final RunLiveControl runtime;
    private final String sessionId;
    /** 本轮问题：MCP 来源的相关度重排按它打分（与主链路同一口径） */
    private final String question;
    /** 本轮创建时的那条通道：新增图片要重发全量 image 事件 */
    private final SseEmitter emitter;
    /** 串行化 image 事件（整体替换语义，见 {@link #publishImageEvent()}）；加锁顺序固定为 imageEventLock → sources */
    private final Object imageEventLock = new Object();
    /** 降级登记的两只容器（与本轮状态袋同一对象引用，不另建） */
    private final List<Map<String, String>> degradations;
    private final Set<String> degradedCodes;

    /** 引用来源清单（ref 编号 = 下标 + 1）：主链路填充后由本轮各工具续编 */
    public final List<Map<String, Object>> sources;
    /** 全局图片编号 → 原始 URL（主链路连续编号，工具来源在同一体系上续编） */
    public final Map<Integer, String> imgIndex;
    /** 全局图片编号 → 描述（入库原文里的 [图片：描述] 按出现顺序对齐） */
    public final Map<Integer, String> imgDescIndex;
    /** 工具来源引用编号 → 该来源图片的全局图片编号清单（重复注册同一块时原样返回，供工具文本重复附清单） */
    public final Map<Integer, List<Integer>> toolRefImages = new HashMap<>();
    /** 已注册的联网/MCP 来源（归一化 URL → 引用编号）：同一 URL 二次命中复用原编号，不重复占号 */
    public final Map<String, Integer> webRefByUrl = new HashMap<>();
    /** 引用文件名映射（docId→fileName）：主链路构建后回填，供工具命中注册来源时取文件名 */
    public volatile Map<String, String> docFileNames;
    /**
     * 文档元数据缓存：主链路的 docFileNames 只覆盖「初始检索命中的文档」，
     * 而精确检索工具可能命中本轮首次出现的文档（映射里没有）→ 用它按需补查，避免引用显示成"未知文档"。
     */
    public volatile com.wenqu.ai.service.document.DocumentMetaCache docMetaCache;
    /** 本轮已注册的 MCP 引用条数（上限 tool.mcpCiteMaxRefs，防引用面板被单轮刷屏） */
    public final AtomicInteger mcpCiteCount = new AtomicInteger();
    /** 本轮联网搜索已执行次数（按工具调用计，一次调用可带 1~4 个查询；配额 webSearch.maxCallsPerTurn；<=0 不限制） */
    public final AtomicInteger webSearchCalls = new AtomicInteger();
    /**
     * 本轮收敛出的重排模型引用（知识库检索工具登记，见 KnowledgeRetrievalTool.SourceRegistrar
     * #registerRoundRerankModel）：咨询来源并入、MCP 来源评分跑在检索工具线程之外，
     * rerank.model 的线程覆盖已撤，凭这份轮级登记复用同一模型。null=本轮无重排模型。
     */
    public volatile String roundRerankModel;

    /** 检索工具线程回调：登记本轮收敛出的重排模型（重复登记以首次为准，一轮只收敛一次） */
    public void registerRoundRerankModel(String modelRef) {
        if (modelRef == null || modelRef.isBlank() || roundRerankModel != null){ return; }
        this.roundRerankModel = modelRef.trim();
    }

    public TurnSourceRegistry(ConfigService configService, RerankService rerankService,
                              KbRetrievalParamService kbRetrievalParams,
                              ImageUrlSigner imageUrlSigner, RunLiveControl runtime,
                              SourceTypeResolver sourceTypeResolver, String sessionId, String question,
                                  SseEmitter emitter,
                              List<Map<String, Object>> sources, Map<Integer, String> imgIndex,
                              Map<Integer, String> imgDescIndex,
                              List<Map<String, String>> degradations, Set<String> degradedCodes) {
        this.configService = configService;
        this.rerankService = rerankService;
        this.kbRetrievalParams = kbRetrievalParams;
        this.imageUrlSigner = imageUrlSigner;
        this.runtime = runtime;
        this.sourceTypeResolver = sourceTypeResolver;
        this.sessionId = sessionId;
        this.question = question;
        this.emitter = emitter;
        this.sources = sources;
        this.imgIndex = imgIndex;
        this.imgDescIndex = imgDescIndex;
        this.degradations = degradations;
        this.degradedCodes = degradedCodes;
    }

    // ==================== 库内 / 子智能体来源注册 ====================

    public List<com.wenqu.ai.agent.subagent.SubAgentConsultService.SourceSink.Registered>
    registerConsultedSources(List<Map<String, Object>> childSources) {
        return new ConsultSourceRegistrar(this, configService, rerankService, kbRetrievalParams)
                .registerConsultedSources(childSources);
    }

    /** 供协作者以本类 logger 输出咨询路径日志（保持日志来源不变）。 */
    void logInfo(String format, Object... args) {
        log.info(format, args);
    }

    /**
     * 工具命中注册：来源进 sources 续编引用编号；来源图片并入全局图片编号体系
     * （imgIndex/imgDescIndex，同一 URL 全局只编号一次，编号与主链路上下文填充连续）。
     * 描述从块原文的 [图片]/[图片：描述] 占位按出现顺序对齐（第 i 个占位 ↔ 第 i 张图，与主链路同口径），
     * 拿不到描述留空（imgFilter rebuild 对空描述放行，不会误剔）。
     * 有新增图片时重发全量 image 事件（前端 onImage 是整体替换，必须发全量已签名清单），
     * 模型后续正文才能引用真实存在的 [图片N]，前端 images[N-1] 才映射得到。
     */
    public KnowledgeRetrievalTool.SourceRegistrar.Registration registerToolSource(HybridRetrievalService.Hit h,
        String snippet) {
        String sourceType = sourceTypeResolver == null ? SourceTypeResolver.INTERNAL
                : sourceTypeResolver.resolve(h.kbId(), h.docId());
        return registerToolSource(h, snippet, sourceType);
    }

    /** 块级来源类型由调用方给（工具/子智能体统一走 {@link #resolve} 口径），与 origin 是两套语义。 */
    public KnowledgeRetrievalTool.SourceRegistrar.Registration registerToolSource(
            HybridRetrievalService.Hit h, String snippet, String sourceType) {
        Integer existing = findExistingSourceRef(h);
        if (existing != null) {
            // 图片清单与来源同锁写入：这里读的也持锁，避免另一路正在给别的来源 put 时读到半更新状态
            synchronized (sources) {
                List<Integer> seqs = toolRefImages.getOrDefault(existing, List.of());
                return new KnowledgeRetrievalTool.SourceRegistrar.Registration(existing, seqs, descsOf(seqs));
            }
        }
        int ref;
        List<Integer> imgSeqs;
        Map<Integer, String> imgDescs;
        boolean imagesAdded;
        synchronized (sources) {
            existing = findExistingSourceRef(h); // 并发注册同一块的双检
            if (existing != null) {
                List<Integer> seqs = toolRefImages.getOrDefault(existing, List.of());
                return new KnowledgeRetrievalTool.SourceRegistrar.Registration(existing, seqs, descsOf(seqs));
            }
            ref = sources.size() + 1;
            Map<String, Object> src = new LinkedHashMap<>();
            src.put("ref", ref);
            src.put("knowledgeId", h.knowledgeId());
            src.put("docId", h.docId());
            String docName = docFileNames != null ? docFileNames.get(h.docId()) : null;
            // 工具命中的文档若不在主链路映射里（本轮首次出现），直接取是 null →
            // 前端会把来源显示成"未知文档"；这里按需补查一次（DocumentMetaCache 自带缓存，代价很低）
            if (docName == null && h.docId() != null && !h.docId().isBlank() && docMetaCache != null) {
                docName = docMetaCache.getFileNames(Set.of(h.docId())).get(h.docId());
            }
            src.put("fileName", docName);
            src.put("title", h.title());
            src.put("snippet", snippet);
            src.put("images", h.images());
            src.put("origin", "TOOL");
            src.put("sourceType", sourceType == null ? SourceTypeResolver.INTERNAL : sourceType);
            // 与主链路口径一致：融合分恒有，重排分仅有则透出
            src.put("score", Math.round(h.score() * 1000) / 1000.0);
            if (h.rerankScore() != null) {
                src.put("rerankScore", Math.round(h.rerankScore() * 1000) / 1000.0);
            }
            sources.add(src);
            // 图片编号与来源编号在同一把锁内落定：assignToolImages 要遍历 imgIndex（LinkedHashMap），
            // 而并行工具调用会同时往 imgIndex 写图 —— 在锁外遍历会抛
            // ConcurrentModificationException，整路工具结果变成错误。
            ToolImageAssigner.Assignment imgs = assignToolImages(h);
            imgSeqs = imgs.seqs();
            // 描述与编号同锁取出：工具文本要把 [图片N：描述] 给模型，模型才知道每张图该插在哪一步
            imgDescs = descsOf(imgSeqs);
            // 与 sources.add 同一把锁：否则并发注册撞到「来源已占号、图片清单还没写入」的窗口，
            // 后到的那一路命中同一块时会拿到空清单（正文配图丢失而非报错，更难发现）。
            toolRefImages.put(ref, imgSeqs);
            imagesAdded = imgs.added();
        }
        // 签名与 SSE 发送仍在 sources 锁外（网络写不应持锁）；image 事件是「全量替换」，
        // 必须串行且每次重读最新快照，否则先快照后发送的两路可能把较短的旧清单盖回去。
        if (imagesAdded) {
            publishImageEvent();
        }
        return new KnowledgeRetrievalTool.SourceRegistrar.Registration(ref, imgSeqs, imgDescs);
    }

    /** 按图片编号取本轮视觉描述（调用方须持 sources 锁；无描述的旧文档给空串） */
    private Map<Integer, String> descsOf(List<Integer> seqs) {
        Map<Integer, String> out = new LinkedHashMap<>();
        for (Integer seq : seqs){ out.put(seq, imgDescIndex.getOrDefault(seq, "")); }
        return out;
    }

    /** 已注册过同一知识块 → 返回既有引用编号（未注册返回 null） */
    private Integer findExistingSourceRef(HybridRetrievalService.Hit h) {
        if (h.knowledgeId() == null){ return null; }
        synchronized (sources) {
            for (Map<String, Object> s : sources) {
                if (h.knowledgeId().equals(s.get("knowledgeId"))) {
                    return (Integer) s.get("ref");
                }
            }
        }
        return null;
    }

    /**
     * 来源图片并入全局编号：URL 去重（全局一张图一个编号），编号延续 imgIndex.size()+1。
     * <p><b>调用方必须持有 {@code sources} 锁</b>：本方法要遍历 imgIndex，而并发工具调用会同时写它。
     * 锁外遍历 {@code imgIndex.values()} 会抛 {@code ConcurrentModificationException}，
     * 使该路工具结果整条变成错误。
     * <p>SSE 发送不在这里做（签名与网络写不应持锁），由调用方在锁外以 {@link #publishImageEvent()} 发全量清单。
     *
     * @return 本次命中的图片编号，以及是否真的新增了图片（决定要不要重发 image 事件）
     */
    private ToolImageAssigner.Assignment assignToolImages(HybridRetrievalService.Hit h) {
        return new ToolImageAssigner(sources, imgIndex, imgDescIndex).assign(h);
    }

    /**
     * 重发全量图片清单。image 帧是「整体替换」语义，所以发送必须串行：
     * 两路工具并发新增图片时，先取快照的一路若后发，会把更长的新清单盖回旧长度，前端直接丢图。
     * 串行块内重读最新快照（读也持 {@code sources} 锁），后发的一定不短于先发的。
     */
    private void publishImageEvent() {
        synchronized (imageEventLock) {
            List<String> raw;
            synchronized (sources) {
                raw = List.copyOf(imgIndex.values());
            }
            List<String> signed = raw.stream().map(imageUrlSigner::signUrl).toList();
            runtime.sendSseEvent(emitter, "image", JSON.toJSONString(signed), sessionId);
        }
    }

    // ==================== MCP 工具结果：引用注册（origin=MCP） ====================

    /**
     * MCP 工具结果注册引用来源：扫描结果文本里的 http(s) URL 逐个注册（origin=MCP，与
     * TOOL/WEB 共用同一编号空间；归一化 URL 复用 webRefByUrl 去重——联网与 MCP 拿到同一
     * 网页合并同号）。返回在原结果后追加「引用来源清单」的文本，模型据此在正文标注 [N]；
     * 无 URL / 超上限时原样返回（纯文本结果不伪造来源，模型强编的 [N] 由终态越界校验剔除）。
     * 约定：只有结果文本显式给出 URL 的内容才可溯源——这是通用 MCP 工具唯一稳定的来源标识
     * （如 Context7 文档片段的「Source: https://…」行）。
     */
    public String registerMcpCitations(String toolName, String result) {
        return new McpCitationRegistrar(configService, rerankService, this)
                .registerMcpCitations(toolName, result);
    }

    /** MCP 引用注册完成的日志（保留在本类 logger 下输出）。 */
    void logMcpRegistered(String toolName, int count) {
        log.info("[MCP] 工具 {} 注册 {} 条引用来源", toolName, count);
    }

    // ==================== 联网搜索：引用注册 / 配额 / 降级（WebSearchTools.WebSearchSink） ====================

    /**
     * 扣减一次联网搜索配额。工具是全局单例，计数必须落在本轮的引用池上——
     * 否则一次搜索会永久占掉后续问答的额度。
     */
    @Override
    public boolean tryConsumeQuota() {
        int max = configService.getInt("webSearch.maxCallsPerTurn", 0);
        if (max <= 0){ return true; }// 0=不限制// 0=不限制
        return webSearchCalls.incrementAndGet() <= max;
    }

    /** 搜索失败挂一条本轮降级提示（fail-loud：让用户看见"为什么没搜成"，而不是静默无结果） */
    @Override
    public void degrade(String code, String message) {
        runtime.addDegradation(degradations, degradedCodes, code, message);
    }

    /**
     * 本轮收敛出的重排模型引用：联网搜索工具跑在弹性线程上，检索工具调用结束即撤掉
     * {@code rerank.model} 线程覆盖，只有走来源池这条通道才能与咨询/MCP 来源共用同一把尺。
     */
    @Override
    public String roundRerankModel() {
        return roundRerankModel;
    }

    /**
     * 本轮问题（工具侧相关度门的判据）：联网搜索结果按它重排后过门，与库内来源同一把尺。
     * <p>由问答侧传入的是<b>改写后的检索查询</b>（多轮指代消解的结果），与主管线判相关的口径一致；
     * 无知识库分支等没有改写查询的路径退化为原句。
     */
    @Override
    public String question() {
        return question;
    }

    /**
     * 联网结果注册为引用来源：与库内来源<b>共用同一编号空间</b>（主链路 [1..N] 续编），
     * 前端角标是按 ref 直接索引 sources 的，另起一套编号必然错位；引用自检也因此能一并校验联网引用。
     * 去重键是归一化 URL（去 utm 等跟踪参数），同一链接不重复占号。
     *
     * @param rerankScore 工具侧按本轮问题重排出的相关度分（ null = 未重排/重排不可用）
     * @return 分配的引用编号（已注册过则返回原编号）
     */
    @Override
    public int register(WebSearchResult r, Double rerankScore) {
        String key = WebSearchService.normalizeUrl(r.url());
        synchronized (sources) {
            Integer existing = webRefByUrl.get(key);
            if (existing != null){ return existing; }
            int ref = sources.size() + 1;
            Map<String, Object> src = new LinkedHashMap<>();
            src.put("ref", ref);
            src.put("origin", "WEB");
            src.put("url", r.url());
            src.put("siteName", r.siteName());
            src.put("title", r.title());
            // snippet 即引用自检的证据（citationConsistencyCheck 取 sources[n-1].snippet）——
            // 联网来源不进 images 图片编号体系（那是库内文档的签名图片，外链图片不适合复用）
            src.put("snippet", r.snippet());
            if (r.publishedAt() != null && !r.publishedAt().isBlank()) {
                src.put("publishedAt", r.publishedAt());
            }
            if (r.score() != null) {
                src.put("score", Math.round(r.score() * 1000) / 1000.0);
            }
            if (rerankScore != null) {
                src.put("rerankScore", Math.round(rerankScore * 1000) / 1000.0);
            }
            sources.add(src);
            webRefByUrl.put(key, ref);
            return ref;
        }
    }

    @Override
    public int register(WebSearchResult r) {
        return register(r, null);
    }

    /**
     * 子轮交回的来源（{@code Map}）→ 父轮可登记的命中块。
     * <p>子轮来源只有 {@code knowledgeId/docId/title/snippet/images/score} 这几项（重排分可选、
     * 有则带上供父轮二次过门与展示）；{@code chunkIndex}/{@code titlePath} 子轮没下发，置空即可——
     * 主链路只有相邻块合并用得到它们。
     *
     * @return 命中块；{@code knowledgeId} 缺失时返回 null（没有知识块身份的来源无法进引用编号体系）
     */
    static HybridRetrievalService.Hit hitFromChildSource(Map<String, Object> src) {
        if (src == null){ return null; }
        String kid = str(src.get("knowledgeId"));
        if (kid == null || kid.isBlank()){ return null; }
        List<String> images = src.get("images") instanceof List<?> l
                ? l.stream().map(String::valueOf).toList() : List.of();
        double score = num(src.get("score"), 0.0);
        Double rerank = src.get("rerankScore") == null ? null
                : Double.valueOf(String.valueOf(src.get("rerankScore")));
        return new HybridRetrievalService.Hit(kid, str(src.get("docId")), str(src.get("title")),
                str(src.get("snippet")), images, score, null, null, rerank, str(src.get("kbId")));
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static double num(Object v, double fallback) {
        if (v == null){ return fallback; }
        try {
            return Double.parseDouble(String.valueOf(v));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
