package com.wenqu.ai.service.chat;

import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.dto.ChatRequest;
import com.wenqu.ai.model.User;
import com.wenqu.ai.run.RunChatService;
import com.wenqu.ai.vo.hitl.HitlSessionEventsVo;
import com.wenqu.ai.service.session.SessionService;

/**
 * 问答运行时门面：一轮问答的<b>外壳</b>都在这里——
 * 会话轮级互斥、断线续跑总线、身份/偏好装载、分派（单一 AgentScope 框架引擎）。
 * <p>推理循环、工具派发、上下文压缩、计划工具面已全部由 AgentScope 框架引擎（{@code agentx} 包）
 * 原生接管；本类不再持有任何生成侧状态，只保留轮级外壳（互斥、把手、看门狗、断线接流，
 * 经 {@link RunLiveControl}）。
 * <p>检索执行在 {@code HybridRetrievalService}/{@code RerankService}，卡片在
 * {@code HitlCardService}，会话状态在框架侧——本类只回答「这一轮谁来做」。
 *
 * @author yuanke
 */
@Service
public class ChatService {

    /**
     * 智能体可覆盖的检索参数白名单：<b>只留“出水”那一层的开关</b>。
     *
     * <p>两阶段分工：知识库管“召回池”（阈值、两路权重、重排模型与窗口，见
     * {@link KbParamCodec}），智能体管“这一轮怎么用检索”（要不要强制关重排、给模型几条）。
     * 同一个键只归一层：运行时线程覆盖会静默压掉库级配置，
     * 库主调好的阈值须从库级取。
     *
     * <p>{@code public}：设置页/默认值端点按同一白名单展示可配置项。
     */
    public static final Set<String> AGENT_QUERY_PARAM_KEYS = Set.of("rerank.enabled");

    private final SessionService sessionService;
    private final ChatIdentityLoader identityLoader;
    private final ChatTurnModelResolver modelResolver;
    private final ChatSessionEventReplay sessionEventReplay;
    private final ChatRejectionRecorder rejectionRecorder;
    private final RunChatService runChatService;

    public ChatService(SessionService sessionService, ChatIdentityLoader identityLoader,
                       ChatTurnModelResolver modelResolver, ChatSessionEventReplay sessionEventReplay,
                       ChatRejectionRecorder rejectionRecorder, RunChatService runChatService) {
        this.sessionService = sessionService;
        this.identityLoader = identityLoader;
        this.modelResolver = modelResolver;
        this.sessionEventReplay = sessionEventReplay;
        this.rejectionRecorder = rejectionRecorder;
        this.runChatService = runChatService;
    }

    /**
     * 处理用户问题（可含上传图片与附件），通过 SSE 流式返回（统一走 Run 状态机；无旧内存轮次链路）。
     */
    public void chat(ChatCommand cmd, SseEmitter emitter) {
        runChatService.start(cmd, emitter);
    }

    /** 团队收件箱唤醒的起轮入口：当前实现直接入 Run 队列并返回 true。 */
    public boolean tryTeamWake(ChatCommand cmd, SseEmitter emitter) {
        try {
            runChatService.start(cmd, emitter);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * 同步预检（HTTP 400）就把这一问挡下时的留痕：400 照旧由调用方抛，但那一问要留在对话里并带上原因。
     * <p>与 {@code rejectTurn} 同一条口径，区别只是这条路没有 SSE 通道可发帧——前端拿 400 的 msg
     * 当场就弹得出错误卡，缺的是「刷一下页面还在」。不补这一笔，用户读到的就是「软件吞了我一句话」。
     * <p>请求体在这里按同一形状拼一份最小命令对象：预检排在命令装配之前，不为一条留痕去挪校验顺序。
     */
    public void recordRejectedQuestion(String sessionId, String userId, ChatRequest request, String message) {
        rejectionRecorder.recordRejectedQuestion(sessionId, userId, request, message);
    }

    /**
     * 模型解析链（优先级从高到低）：会话级覆盖（聊天页手动切换）> 用户个人默认模型。
     * 值为引用（providerId/modelId）或遗留纯模型名均可，供应商网关路由由 DynamicOpenAiChatModel 按引用解析；
     * 智能体不绑定聊天模型，也没有全局兜底——均未配置时返回空串，由调用方 fail-loud 引导配置。
     */
    private String resolveModel(String modelOverride, User prefUser) {
        if (modelOverride != null && !modelOverride.isBlank()){ return modelOverride.trim(); }
        if (prefUser != null && prefUser.getDefaultModel() != null && !prefUser.getDefaultModel().isBlank()) {
            return prefUser.getDefaultModel();
        }
        return "";
    }

    /**
     * 本轮该用哪个模型引用：请求覆盖 &gt; 会话固定 &gt; 个人默认；返回空串＝全链未配置（调用方 fail-loud）。
     * <p>公开是因为并列的第二套运行时（AgentScope 框架引擎）必须问得到<b>同一条</b>解析链：
     * 它不能只拿「请求里的 model」——用户靠个人默认作答时，框架侧同样要靠这条链解析路由。
     */
    public String modelRefFor(String modelOverride, String sessionId, User prefUser) {
        String effective = modelOverride != null && !modelOverride.isBlank()
                ? modelOverride.trim() : sessionService.sessionModelOf(sessionId);
        return resolveModel(effective, prefUser);
    }

    /** 同上，但从这一轮的命令自己算（框架引擎按轮问一次）。 */
    public String modelRefFor(ChatCommand cmd) {
        return modelRefFor(cmd.getModelOverride(), cmd.getSessionId(), identityLoader.loadPrefUser(cmd.getUserId()));
    }

    /**
     * 本轮生效模型，外加「这一轮该对用户交代什么」。解析次序与 {@link #modelRefFor} 完全相同
     * （请求覆盖 &gt; 会话固定 &gt; 个人默认），差别是撞上已停用的模型时不再把坏引用发给上游。
     * <ul>
     *   <li><b>会话固定失效</b>：清掉这一条会话的选择、回落个人默认，并把改动说出来。会话里钉着的
     *       是某次点选留下的串，用户早就不记得它，留着只会每轮撞一次上游报错。</li>
     *   <li><b>请求显式携带的失效</b>：不动任何已存的选择、也不换模型——那是用户这一轮点名的，
     *       替他猜等于改他的指令。</li>
     *   <li><b>个人默认失效</b>：同样不自动改（那是他显式设的），只报错并说清去哪儿改。</li>
     * </ul>
     *
     * @param ref             本轮该用的引用（空=不能用）
     * @param fallbackNotice  非空=本轮改动了用户存过的选择，必须留一行可见记录给他
     * @param unusableMessage 非空=这一轮不该发起，调用方按 fail-loud 出错并原样说出这句话
     */
    public record TurnModel(String ref, String fallbackNotice, String unusableMessage) {
        public boolean usable() {
            return unusableMessage == null && ref != null && !ref.isBlank();
        }
    }

    /**
     * 本轮模型解析入口（两条运行时按轮各问一次）。解析交给 {@link ChatTurnModelResolver#resolve}；
     * 解析出可用引用时顺手把它补记为会话的模型（{@link SessionService#recordTurnModel}）——
     * 会话行上的 model 从此兼有"上一轮实际生效"的语义，右下角选择器隔天回显的就是它，
     * 下一轮解析也优先钉在它上；补记是 best-effort，写失败不影响本轮。
     */
    public TurnModel resolveTurnModel(ChatCommand cmd) {
        TurnModel turn = modelResolver.resolve(cmd);
        if (turn.usable()){ sessionService.recordTurnModel(cmd.getSessionId(), turn.ref()); }
        return turn;
    }

    /**
     * 非问答轮（手动压缩 /compact）的生效模型解析：显式指定 &gt; 个人默认；返回空串表示未配置，
     * 由调用方 fail-loud 引导用户选模型（与问答轮同一解析顺序，避免两条路走进不同模型）
     */
    public String resolveChatModel(String userId, String modelOverride) {
        return resolveModel(modelOverride, identityLoader.loadPrefUser(userId));
    }

    /**
     * 会话事件账本的<b>分轮回放</b>（{@code GET /session/{id}/events} 的实现），委托回放协作者。
     */
    public HitlSessionEventsVo listSessionEvents(String sessionId, String uid, Integer turns, String turn) {
        return sessionEventReplay.listSessionEvents(sessionId, uid, turns, turn);
    }
}
