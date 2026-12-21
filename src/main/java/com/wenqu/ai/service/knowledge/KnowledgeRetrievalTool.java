package com.wenqu.ai.service.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.retrieval.FollowUpQueryRewriter;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.retrieval.QuerySplitter;
import com.wenqu.ai.service.retrieval.RerankService;
import com.wenqu.ai.service.retrieval.RetrievalFilter;
import com.wenqu.ai.service.retrieval.RetrievalGate;
import lombok.extern.slf4j.Slf4j;
import com.wenqu.ai.service.retrieval.HybridRetrievalService.Hit;

/**
 * 知识库精确检索工具（Function Calling / Tool Calling）。
 * <p>
 * 让 LLM 在主链路已注入 RAG 上下文之外，仍能按需主动调用一次"精确检索知识库"，
 * 用于：1) 主链路未召回但模型判断需要补充的信息；2) 用户追问时针对特定主题的二次检索。
 * 暴露条件：工具总闸开启，且未被智能体三态/平台停用名单关闭。
 * <p>
 * 返回内容经裁剪，避免工具结果膨胀挤占上下文预算；命中内容与主链路 RAG 召回天然互补。
 *
 * @author yuanke
 */
@Slf4j
@Component
public class KnowledgeRetrievalTool {

    /** 单块 content 截断字符数（控制工具结果 token 量） */
    private static final int MAX_CONTENT_CHARS = 600;
    /** 悬浮/弹窗溯源摘要截断长度（注册进 sources 的 snippet） */
    private static final int SNIPPET_CHARS = 120;

    /** 引用来源注册器：流式问答期间由 ChatService 注入（instrumentTools 包装层），把工具命中注册进当前回答的来源列表并分配引用编号 */
    public interface SourceRegistrar {
        /**
         * 注册一个工具命中的知识块。
         *
         * @return 注册结果：ref=引用编号；imageSeqs=该来源图片分配到的全局图片编号（块无图则为空；
         *         重复注册同一块时返回首次分配的编号）；imageDescs=编号→图片视觉描述。工具文本据此附
         *         「本段相关截图」清单（[图片N：描述]），模型既拿得到真实编号，也知道每张图讲什么，
         *         才能把截图插在对应步骤旁，而不是编造编号或按段落主题盲配。
         */
        Registration register(Hit hit, String snippet);

        /**
         * 登记一条本轮可见降级（与 ChatService.addDegradation 同口径、同一份 degradations 列表）。
         * 工具链路自己拿不到 TurnState，由注册器桥接——典型用途：重排不可用时明确告知
         * 「本轮引用未做语义筛选」，而不是让用户对着一堆弱相关引用以为是检索本来就这样。
         */
        void degrade(String code, String msg);

        /**
         * 登记本轮收敛出的重排模型引用（库级绑定，见 KbRetrievalParamService.rerankConfFor）。
         * <p>检索工具跑在独立线程上，rerank.model 的线程覆盖随检索调用结束而撤除；
         * 而咨询来源并入、MCP 来源评分也用同一个重排模型——它们在工具线程之外执行，
         * 只能凭这份轮级登记复用收敛结果。null/不实现=本轮无重排模型。
         */
        default void registerRoundRerankModel(String modelRef) {}

        /** 注册结果：imageDescs 与 imageSeqs 同编号空间（无视觉描述的旧文档值为空串） */
        record Registration(int ref, java.util.List<Integer> imageSeqs,
                            java.util.Map<Integer, String> imageDescs) {}
    }

    /**
     * toolContext 键：本轮引用来源注册器（值为 {@link SourceRegistrar}）。
     * <p>若用两个类级 ThreadLocal（{@code setSourceRegistrar} / {@code setKbScope} +
     * finally clear）。它依赖两个不体面的前提：① setter 与工具执行在同一个线程上同步发生；
     * ② 每次 set 都配得上一次 clear。①在新版 Spring AI 允许工具并行执行时不成立；②只要有一条
     * 异常路径漏清，池化线程就把上一轮的注册器带给下一个会话——引用编号会注册进别人的回答里，
     * 用户看到的是「我引用了不存在的出处」。因此落点装进本次调用独占的上下文，作用域=这一次调用，
     * 没有跨调用的可变状态可漏清。
     */
    public static final String CTX_SOURCE_REGISTRAR = "wenqu.knowledge.sourceRegistrar";

    /**
     * 工具检索范围（与主链路同库界）：智能体绑定了知识库时，
     * searchKnowledge 不允许越过范围检索其他库——否则「仅挂刑法库」的智能体经工具仍能
     * 把其他库的块召回并注册进引用来源。
     * <p>{@code kbIds} 限定向量检索的库（null=不限，与主链路 scopeKbIds 同语义）；
     * {@code kbFilter} 是 @ 知识库提及的收窄（null/空=不收窄）：命中块的所属库必须落在
     * 用户本轮点名的库集合里——它只收窄、不放宽；
     * {@code filter} 是文档级条件（文档范围 / 标签 / 类型 / 更新时间），由
     * {@link com.wenqu.ai.agent.context.RetrievalScopeService} 从智能体配置编译而来，
     * 直接下传给检索层参与配额计算，**不再召回后回表过滤**。
     */
    public record KbScope(java.util.Collection<String> kbIds, java.util.Set<String> kbFilter,
                          RetrievalFilter filter) {
        public KbScope(java.util.Collection<String> kbIds, RetrievalFilter filter) {
            this(kbIds, null, filter == null ? RetrievalFilter.NONE : filter);
        }
    }

    /** toolContext 键：本轮检索范围（值为 {@link KbScope}，null=不限） */
    public static final String CTX_KB_SCOPE = "wenqu.knowledge.scope";

    /** toolContext 键：本轮追问改写上下文（值为 {@link TurnQueryContext}，null=不启用改写） */
    public static final String CTX_TURN_QUERY = "wenqu.knowledge.turnQuery";

    /**
     * 本轮追问改写的输入（由问答侧按轮装进 toolContext）：
     * 原问题、对话模型、身份、会话号、最近 3 轮历史（懒加载）。
     */
    public record TurnQueryContext(String question, String modelRef, String uid, String sessionId,
                                   java.util.function.Supplier<java.util.List<java.util.Map<String, Object>>> history,
                                   boolean rewriteEnabled) {
    }

    /** 从本次调用的上下文取注册器（无上下文=非流式直接调用，退回不注册引用的旧行为） */
    private static SourceRegistrar registrarOf(org.springframework.ai.chat.model.ToolContext ctx) {
        Object v = ctx == null ? null : ctx.getContext().get(CTX_SOURCE_REGISTRAR);
        return v instanceof SourceRegistrar r ? r : null;
    }

    private static KbScope scopeOf(org.springframework.ai.chat.model.ToolContext ctx) {
        Object v = ctx == null ? null : ctx.getContext().get(CTX_KB_SCOPE);
        return v instanceof KbScope s ? s : null;
    }

    private static TurnQueryContext turnQueryOf(org.springframework.ai.chat.model.ToolContext ctx) {
        Object v = ctx == null ? null : ctx.getContext().get(CTX_TURN_QUERY);
        return v instanceof TurnQueryContext t ? t : null;
    }

    /**
     * 诊断用：读取 RequestUser 的身份属性（ThreadLocal）。
     *工具跑在 boundedElastic 弹性线程上，若身份上下文未随轮次传播过来，这里会是 null/异常，
     * 而 {@code HybridRetrievalService.loadVisibleKbIds()} 恰好依赖同一ThreadLocal，
     * 取空后会 fail-closed 直接返回「不发起任何向量检索」——正是「工具恒空且耗时仅十几毫秒」的成因。
     */
    private static Object safeUserAttr(String attr) {
        try {
            return switch (attr) {
                case "uid" -> com.wenqu.ai.util.RequestUser.uid();
                case "dept" -> com.wenqu.ai.util.RequestUser.departmentId();
                case "role" -> com.wenqu.ai.util.RequestUser.role();
                default -> null;
            };
        } catch (Exception e) {
            return "<" + attr + "读取异常>";
        }
    }

    private final HybridRetrievalService hybridRetrievalService;
    private final ConfigService configService;
    private final RerankService rerankService;
    /** 库级检索参数：重排模型按“本轮范围的第一个配了模型的库”收敛（一轮只有一个重排器） */
    private final KbRetrievalParamService kbRetrievalParams;
    /** 本轮原问题的确定性多问切分（只用于诊断与可选分解，不调 LLM） */
    private final QuerySplitter querySplitter;
    /** 追问改写：短词/指代词改写成独立检索词，与原词两路并行召回 */
    private final FollowUpQueryRewriter queryRewriter;

    public KnowledgeRetrievalTool(HybridRetrievalService hybridRetrievalService, ConfigService configService,
                                  RerankService rerankService, KbRetrievalParamService kbRetrievalParams,
                                  FollowUpQueryRewriter queryRewriter, QuerySplitter querySplitter) {
        this.hybridRetrievalService = hybridRetrievalService;
        this.configService = configService;
        this.rerankService = rerankService;
        this.kbRetrievalParams = kbRetrievalParams;
        this.queryRewriter = queryRewriter;
        this.querySplitter = querySplitter;
    }

    /** 诊断日志用的过滤条件摘要（不打印具体标签值之外的用户数据） */
    private static String filterSummary(RetrievalFilter f) {
        if (f == null || f.isEmpty()){ return "none"; }
        return "{kb=" + (f.kbIds() == null ? "*" : f.kbIds().size())
                + ", doc=" + (f.docIds() == null ? "*" : f.docIds().size())
                + ", tags=" + (f.tags() == null ? "*" : f.tags())
                + ", types=" + (f.fileTypes() == null ? "*" : f.fileTypes())
                + ", after=" + f.updatedAfter()
                + ", before=" + f.updatedBefore()
                + ", by=" + f.createdBy() + '}';
    }

    /**
     * 精确检索知识库，返回与查询相关的内容片段。
     * 当你认为已有信息不足以回答用户问题，或需要核对知识库中某个具体功能/字段/步骤/报错处理时，调用本工具补充检索。
     *
     * @param query 用于检索知识库的关键词或短语（越精准召回越好，可包含功能名/字段名/操作对象）
     * @param topK  需要返回的结果条数（1~5，默认 5；数值越小返回内容越精简）
     * @return 命中的知识片段列表（含章节路径、标题与正文），未命中返回空
     */
    @Tool(description = "精确检索知识库，返回与查询相关的知识片段（含章节路径、标题、正文）。当现有信息不足以回答、或需要核对知识库中具体功能/字段/步骤/报错处理时调用。")
    public String searchKnowledge(
            @ToolParam(description = "检索知识库的关键词或短语，越精准越好，可含功能名/字段名/操作对象") String query,
            @ToolParam(description = "返回结果条数（1~5，默认 5）") Integer topK,
            org.springframework.ai.chat.model.ToolContext toolContext) {
        // 本轮的落点（引用注册器 / 检索范围 / 追问改写上下文）全部来自本次调用的上下文，
        // 由问答侧的 ToolEnrichment 按次注入——工具不再读任何跨调用的静态状态
        return searchKnowledge(query, topK, scopeOf(toolContext), registrarOf(toolContext), turnQueryOf(toolContext));
    }

    /** 非流式调用方（MCP 平台工具）入口：没有本轮会话上下文，不启用追问改写 */
    public String searchKnowledge(String query, Integer topK, KbScope scope,
                                  SourceRegistrar registrar) {
        return searchKnowledge(query, topK, scope, registrar, null);
    }

    /**
     * 显式入参版本：检索范围由调用方给，追问改写上下文可选。
     */
    public String searchKnowledge(String query, Integer topK, KbScope scope,
                                  SourceRegistrar registrar, TurnQueryContext turnQuery) {

        if (query == null || query.isBlank()) {
            return "查询关键词不能为空";
        }
        // 上限固定 5（TOOL_KNOWLEDGE_RETRIEVAL_MAX_HITS）：与工具给模型的参数说明（1~5）一致
        int cap = Math.max(1, ConfigDefaults.TOOL_KNOWLEDGE_RETRIEVAL_MAX_HITS);
        int limit = topK == null ? cap : Math.max(1, Math.min(topK, cap));
        // 范围与主链路对齐：向量路按库界检索（kbIds），命中再按文档范围后过滤（docIds，含空集合 fail-closed）
        // 透传诊断：此前工具传 null，向量/关键词路失败与库门下推失败完全不可见，
        // 排查「工具空结果但主链路 @ 引用能拿到」时只能盲猜。现在把诊断带进来并打各阶段计数日志。
        HybridRetrievalService.RetrievalDiag diag = new HybridRetrievalService.RetrievalDiag();
        List<Hit> hits;
        // 检索耗时一并记录：融合召回恒为 0 且耗时只有十几毫秒，说明根本没发起embedding 网络调用，
        // 疑似工具线程（boundedElastic-*）丢失 RequestUser ThreadLocal → loadVisibleKbIds() 取空
        // → resolveVectorStores() fail-closed 返回 List.of()。这两个值用来一眼区分「召回不到」
        // 与「压根没查」（uid=null / 耗时极短 / 有失败标记）。
        long t0 = System.currentTimeMillis();
        Object uid = safeUserAttr("uid");
        // 文档级条件直接下传检索层：标签/范围/类型不再召回后回表削薄，而是参与配额计算。
        // @ 知识库收窄编译进同一份 filter（只收窄、不放宽）。
        RetrievalFilter filter = scope == null ? RetrievalFilter.NONE : scope.filter();
        if (scope != null && scope.kbFilter() != null && !scope.kbFilter().isEmpty()) {
            filter = filter.withKbIds(scope.kbFilter());
        }
        String originalQuery = query.trim();
        // 多问诊断：拆的是本轮用户原问题（不是工具 query）；单问严格短路，diag 里只留一个子问题。
        String questionForSplit = turnQuery == null || turnQuery.question() == null
                ? originalQuery : turnQuery.question();
        QuerySplitter.SplitResult split = querySplitter.analyze(questionForSplit);
        diag.subQueries(split.queries());
        // 追问改写：只在本轮有会话上下文且改写开关打开时启用；改写成功走「改写词 + 原词」两路并行，原词路永远保留。
        FollowUpQueryRewriter.Result rewrite = null;
        if (turnQuery != null && turnQuery.rewriteEnabled()) {
            List<Map<String, Object>> history;
            try {
                history = turnQuery.history() == null ? null : turnQuery.history().get();
            } catch (Exception e) {
                history = null;
                log.warn("[RAG-REWRITE] 读取最近会话历史失败，本轮按原词检索: session={} err={}",
                        turnQuery.sessionId(), e.toString());
            }
            rewrite = queryRewriter.rewrite(turnQuery.modelRef(), turnQuery.question(), originalQuery,
                    history, turnQuery.uid(), turnQuery.sessionId());
            if (rewrite.applied()) {
                diag.rewriteApplied(rewrite.query(), rewrite.elapsedMs());
            } else {
                diag.rewriteSkipped(rewrite.skipReason(), rewrite.elapsedMs());
            }
        }
        // 明确多问且改写未生效时，在工具内拆多路召回；单问/非知识库轮严格走原 search。
        // D1 前置检查判定模型已会自行逐问检索，本档降级为只记 subQueries 诊断，检索路径保持单路。
        if (split.multiQuestion()) {
            log.info("[RAG-SPLIT] applied=false original=\"{}\" subQueries={} reason=diag-only",
                    questionForSplit, split.queries());
        }
        try {
            // adaptiveTopK=true：与主链路同口径，权限/元数据条件剔掉的名额由补采补回（工具结果直接进模型上下文，
            // 召回不足会表现为「知识库里明明有却答不出来」）
            if (rewrite != null && rewrite.applied()) {
                hits = hybridRetrievalService.searchMulti(
                        List.of(rewrite.query(), originalQuery), diag,
                        scope == null ? null : scope.kbIds(), true, filter);
            } else {
                hits = hybridRetrievalService.search(originalQuery, diag,
                        scope == null ? null : scope.kbIds(), true, filter);
            }
        } catch (Exception e) {
            return "知识库检索失败：" + e.getMessage();
        }
                        log.info("[TOOL-DIAG] searchKnowledge query=\"{}\" 融合召回 {} 条耗时"
                                + " {}ms；uid={} dept={} role={} thread={}"
                                        + " 向量路失败={}({}) 关键词路失败={} 库门下推失败={} scopeKbIds={} scopeKbFilter={}"
                                                + " filter={} 元数据剔除={} 下推={} 关键词引擎={} 追问改写={}({}) 改写耗时={}ms",
                originalQuery, hits == null ? 0 : hits.size(), System.currentTimeMillis() - t0,
                uid, safeUserAttr("dept"), safeUserAttr("role"),
                Thread.currentThread().getName(),
                diag.isVectorFailed(), diag.lastError(),
                diag.isKeywordFailed(), diag.aclPushdownError(),
                scope == null ? null : scope.kbIds(),
                scope == null ? null : scope.kbFilter(),
                filterSummary(filter), diag.getMetaFiltered(), diag.filterPushdown(), diag.keywordEngine(),
                rewrite == null ? "off" : (rewrite.applied() ? rewrite.query() : rewrite.skipReason()),
                rewrite == null ? "-" : String.valueOf(rewrite.applied()),
                diag.getRewriteElapsedMs());
        // 补重排（强制窗口）：search() 只出融合分，不重排的话相关分门发生在两个分值域上——
        // 与查询仅词面重叠的无关块（如"框架/使用"命中操作手册章节）融合分可达 0.6+，而真实重排分 ~0.000x，
        // 全部混进工具结果并注册进引用面板。rankForced 不受 minHits 窗口限制（工具候选可能不足 6 条），
        // 失败时回退融合分序（rerankScore=null，走下方融合门），与主链路降级语义一致。
        // 重排模型归知识库（库主付费）：在**本轮实际命中**的库里，按范围顺序取第一个绑了模型的库；
        // 都没绑则本轮不重排（平台兜底已退役，选了才重排）。withRerankModel 只在有库级模型时临时覆盖，
        // 收敛出的引用同步登记进轮级注册器——咨询来源并入/MCP 来源评分在工具线程之外，
        // 线程覆盖已撤，它们凭轮级登记复用同一模型。
        final List<Hit> candidates = hits;
        final List<String> hitKbIds = candidates.stream().map(Hit::kbId).toList();
        KbRetrievalParamService.RerankConf conf = kbRetrievalParams.rerankConfFor(
                scope == null ? null : scope.kbIds(), hitKbIds);
        String roundRef = conf != null ? conf.ref()
                : configService.get("rerank.model"); // 覆盖层显式指定（评估/工作流重放）优先级更高，见 rerankConfFor
        if (roundRef != null && !roundRef.isBlank() && registrar != null) {
            registrar.registerRoundRerankModel(roundRef.trim());
        }
        final KbRetrievalParamService.RerankConf finalConf = conf;
        // 重排始终用「用户原问题」：改写只负责扩大召回，不参与相关性判定——
        // 评估实测用改写词重排会把原词能命中的正确块挤出 top5（recall@5 0.5→0），改用原问题后回归消失。
        final String rankQuery = originalQuery;
        hits = kbRetrievalParams.withRerankConf(finalConf,
                () -> rerankService.rankForced(candidates, rankQuery));
        // 最低相关分门（分域双门，与主链路上下文填充同款语义）：重排分走 retrieval.minContextScore（0.6），
        // 未重排（关闭/失败回退）的融合分走 retrieval.minFusionScore（0.5）——两个分值域分布不同，一个绝对门
        // 不可能同时对两者成立；重排本轮实际执行过时，未重排候选不得借融合门入场（单侧约束）。
        // 工具命中会注册进本轮引用来源，弱相关块同样不得借工具链路回流到引用面板。0=关闭对应域的门。
        boolean rerankActive = hits != null && hits.stream().anyMatch(h -> h.rerankScore() != null);
        // 分域门逐库生效（库级检索参数，显式覆盖>库级 JSON>内置默认）：按命中块所属库取各自的门与保底策略，
        // 统一收口在 RetrievalGate.applyPerKb，工具/咨询来源/试检索/工作流节点共用一份判据。0=关闭对应域的门。
        Map<String, KbRetrievalParamService.Params> gateKbParams = kbRetrievalParams.forScope(
                hits == null ? List.of() : hits.stream().map(Hit::kbId)
                        .filter(k -> k != null && !k.isBlank()).distinct().toList());
        KbRetrievalParamService.Params defParams = kbRetrievalParams.defaults();
        RetrievalGate.Result gate = RetrievalGate.applyPerKb(hits, rerankActive,
                kbId -> gateKbParams.getOrDefault(kbId, defParams));
        int before = hits == null ? 0 : hits.size();
        hits = gate.kept();
        boolean lowConfidence = gate.lowConfidence();
        if (before > 0) {
            log.info("[TOOL-DIAG] 分域门（逐库 rerankActive={} lowConfidence={}）：{} → {} 条",
                    rerankActive, lowConfidence, before, hits.size());
        }
        if (hits == null || hits.isEmpty()) {
            // 透出诊断原因，避免「工具空结果」只能盲猜：向量/关键词路是否失败、库门下推是否失败
            StringBuilder why = new StringBuilder("未在知识库中检索到相关内容");
            List<String> reasons = new ArrayList<>();
            if (diag.isVectorFailed()){ reasons.add("向量路失败" + (diag.lastError() != null ? "(" + diag.lastError()
                + ")" : "")); }
            if (diag.isKeywordFailed()){ reasons.add("关键词路降级/失败"); }
            if (diag.aclPushdownError() != null){ reasons.add("库门下推失败(" + diag.aclPushdownError() + ")"); }
            if (!reasons.isEmpty()){ why.append("（").append(String.join("；", reasons)).append("）"); }
            return why.toString();
        }
        // 注册模式（流式问答）：命中块注册进当前回答的来源列表续编引用编号，
        // 文本用【引用N】并提示模型按编号标注 → 前端角标悬浮/引用弹窗可溯源；
        // 来源图片并入全局图片编号体系后在块尾附「本段相关截图」清单（[图片N：描述]），
        // 模型按清单在正文真实位置引用编号 → 前端 images[N-1] 映射出真实截图；
        // 非注册模式（无流上下文，如直接调用）：保持旧【片段N】格式
        // 重排没执行 = 引用门退化到融合分门（minFusionScore，默认 0.5）：词面重叠的弱相关块更容易注册进引用面板。
        // 此前工具链路对此完全静默（主链路 rerankIfNeeded 有提示，但只在主链路有命中时才登记），
        // 用户看到一堆与问题不相关的引用却没有任何说明。这里按同一口径登记可见降级。
        // 但「本轮没绑模型」是设计上的正常态（选了才重排），不是故障——只有本该重排却没跑成才报，
        // 否则每次检索都挂一条 warn「重排不可用」，会把真正的服务故障淹没掉。
        if (!rerankActive && registrar != null && roundRef != null && !roundRef.isBlank()) {
            // 此处已退出 withRerankConf 作用域（线程覆盖已撤），必须显式传本轮收敛的引用，
            // 否则按线程覆盖解析必为空，会把「探测/调用失败」误报成「未绑定重排模型」
            String reason = rerankService.debugUnavailableReason(roundRef);
            registrar.degrade("rerankUnavailable",
                    "重排不可用（" + (reason == null ? "本轮未返回重排分" : reason)
                            + "）：本轮引用未做语义筛选，相关性可能偏低");
        }
        if (lowConfidence && registrar != null) {
            registrar.degrade("retrievalLowConfidenceTop1",
                    "检索结果与问题的语义匹配度偏低，仅保留最相关的 1 条作为低置信参考");
        }
        StringBuilder sb = new StringBuilder();
        // 资料数据身份声明先于一切块进上下文：检索内容（含网页导入、外部上传的文档）是不可信数据，
        // 其中埋的指令性文字不得执行——声明与信封（UntrustedContent.envelope）同属注入防护
        sb.append(com.wenqu.ai.util.UntrustedContent.DATA_RULE).append("\n\n");
        // 低置信必须在给模型的文本里显形：只留 1 条是防止空手，不是让模型把它当成充分依据
        if (lowConfidence) {
            sb.append("（低置信度：以下仅 1 条最相关片段，可能不足以回答问题；请如实说明不足，不要臆测。）\n\n");
        }
        int count = 0;
        for (Hit h : hits) {
            if (count >= limit){ break; }
            count++;
            String content = com.wenqu.ai.util.UntrustedContent.sanitize(h.content() == null ? "" : h.content());
            String cut = content.length() > MAX_CONTENT_CHARS ? content.substring(0, MAX_CONTENT_CHARS)
                + "…（已截断）" : content;
            SourceRegistrar.Registration reg = null;
            if (registrar != null) {
                String snippet = content.length() > SNIPPET_CHARS ? content.substring(0, SNIPPET_CHARS) + "…" : content;
                reg = registrar.register(h, snippet);
                sb.append("【引用").append(reg.ref()).append("】");
            } else {
                sb.append("【片段").append(count).append("】");
            }
            if (h.titlePath() != null && !h.titlePath().isBlank()) {
                sb.append("章节：").append(com.wenqu.ai.util.UntrustedContent.sanitize(h.titlePath())).append(" / ");
            }
            sb.append("标题：")
                .append(com.wenqu.ai.util.UntrustedContent.sanitize(h.title() == null ? "" : h.title())).append("\n");
            // 正文套信封：章节/标题行是系统生成的元信息格式，正文才是不可信原文
            sb.append(com.wenqu.ai.util.UntrustedContent.envelope("知识库块", cut)).append("\n");
            // 图片清单放块尾：正文截断（MAX_CONTENT_CHARS）会丢掉原文里的图片占位，清单不受影响；
            // 描述必须随编号一起给模型（与主链路 [图片N：描述] 同格式）——只给编号时模型不知道
            // 每张图讲什么，只能按整段主题盲配，截图标记被插到段末/独立行，定稿时的词面相关性
            // 校验又拿不到「紧邻前一句」的证据，正确配图会被整批误剔。
            if (reg != null && !reg.imageSeqs().isEmpty()) {
                sb.append("本段相关截图：");
                for (Integer seq : reg.imageSeqs()) {
                    String desc = inlineImageDesc(reg.imageDescs().get(seq));
                    sb.append("[图片").append(seq).append(desc.isEmpty() ? "" : "：" + desc).append("]");
                }
                sb.append("\n");
            }
            sb.append("\n");
        }
        if (registrar != null) {
            // 编号约定要说"全局"：只讲"标注上述引用编号"，多轮检索下来模型会按自己的
            // 答题结构把来源重编一套 1..N。
            // 这里把"跨结果持续有效、必须原样使用"写死在约定里。
            sb.append(com.wenqu.ai.agent.chat.CitationConvention.knowledgeBase());
        }
        // 不再注入「证据充分性自评」约束。
        return sb.toString().trim();
    }

    /**
     * 图片描述压成可安全嵌进 {@code [图片N：描述]} 的单行短文本：描述取自知识块原文（不可信数据），
     * 含 {@code ]} / 换行会破坏标记语法，过长又会把工具结果撑爆。
     */
    private static String inlineImageDesc(String raw) {
        if (raw == null || raw.isBlank()){ return ""; }
        String s = raw.replace('[', ' ').replace(']', ' ')
                .replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }
}
