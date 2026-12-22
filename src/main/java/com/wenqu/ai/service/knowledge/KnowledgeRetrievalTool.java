package com.wenqu.ai.service.knowledge;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.retrieval.HybridRetrievalService.Hit;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.retrieval.FollowUpQueryRewriter;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.retrieval.QuerySplitter;
import com.wenqu.ai.service.retrieval.RerankService;
import com.wenqu.ai.service.retrieval.RetrievalFilter;
import lombok.extern.slf4j.Slf4j;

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

    private final KnowledgeRetrievalPipeline pipeline;

    public KnowledgeRetrievalTool(HybridRetrievalService hybridRetrievalService, ConfigService configService,
                                  RerankService rerankService, KbRetrievalParamService kbRetrievalParams,
                                  FollowUpQueryRewriter queryRewriter, QuerySplitter querySplitter) {
        this.pipeline = new KnowledgeRetrievalPipeline(hybridRetrievalService, configService, rerankService,
                kbRetrievalParams, querySplitter, queryRewriter, new KnowledgeRetrievalGate(kbRetrievalParams));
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
        // 本轮的落点（引用注册器 / 检索范围 / 追问改写上下文）全部来自本次调用的上下文，
        // 由问答侧的 ToolEnrichment 按次注入——工具不再读任何跨调用的静态状态。
        // 检索耗时、诊断计数与分域门由 pipeline 统一收口；文本渲染由 renderer 负责。
        KnowledgeRetrievalPipeline.Outcome outcome = pipeline.retrieve(query, scope, registrar, turnQuery);
        if (outcome.earlyResult() != null) {
            return outcome.earlyResult();
        }
        return KnowledgeResultRenderer.render(outcome, limit, registrar);
    }
}
