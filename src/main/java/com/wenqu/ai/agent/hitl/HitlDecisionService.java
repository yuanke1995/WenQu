package com.wenqu.ai.agent.hitl;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentMap;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;
import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.service.chat.SessionLiveHub;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.vo.hitl.HitlApprovalRecordVo;
import com.wenqu.ai.vo.hitl.HitlAskCardVo;
import com.wenqu.ai.vo.hitl.HitlAskQuestionVo;
import com.wenqu.ai.vo.hitl.HitlPlanCardVo;
import com.wenqu.ai.vo.hitl.HitlToolApprovalVo;
import lombok.extern.slf4j.Slf4j;

/**
 * 人在回路裁决服务。
 * <p>三张卡共用同一套「挂起—恢复」管道：内存 future 阻塞着等人的那根线程 + c_ai_tool_approval 里一条
 * PENDING 记录（卡片的权威源）+ SSE 卡片（只触达正开着页面的人）+ 站内通知（人不在页面时的可感知面，
 * 由问答运行时发起，不在本类）。本类只管前两件：<b>谁的哪张卡还挂在等、裁决怎么落终态、
 * 刷新或换设备后怎么把它捞回来</b>。
 * <p>SSE 下发与阻塞等待仍在运行时里（它们持有本轮的 emitter 与计时），因为通道是「这一轮」的出口，
 * 不是卡片的内容。
 * <p><b>为什么登记表是实例字段而不是 static</b>：静态 Map 让任何代码都能绕过
 * 方法签名往本轮状态上伸手，会形成跨类共享的可变口袋；收成实例字段后唯一的持有者就是本类，
 * 外面只能经 {@code openX} / {@code resolveX} / {@code terminateSessionWaits} 进来。
 * 语义等价：Spring 单例 + 本类只被这一个 bean 实例化，static 与实例字段在这里指向同一张表。
 * <p><b>一条不能破的顺序</b>：卡片落终态必须在掐流之前。见
 * {@link #terminateSessionWaits}。两个方法的先后由本类在一个方法内部保证。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class HitlDecisionService {

    // ==================== 提问卡的本轮限制（执行期 askUser 与计划前澄清共用一份口径） ====================

    /** askUser 单轮提问上限：防模型把「一问一答」变成刷屏循环；正常澄清 1~2 问足够 */
    public static final int MAX_ASKS_PER_TURN = 3;

    /** askUser 单张卡片承载的问题上限（一卡多问）：超出则整卡拒绝、让模型合并后重问。
     *  刻意不做「静默截断保留前 N」：截断会让模型拿到的答案数组比它自己传入的问题数短，
     *  下标对不上（模型会把第 N 个答案当成第 N+1 问的），且界面上会出现「有问无答」的残缺问。 */
    public static final int MAX_QUESTIONS_PER_CARD = 6;

    /** askUser 单题候选上限：卡面固定「3 个候选 + 1 行自由输入」共 4 行，超过就不像选择题而像阅读理解。
     *  模型给多了按前 N 个截断（第一项是推荐项，截掉的是次选），不整题丢弃——丢题会让答案数组与模型
     *  传入的问题数对不上，界面上还会出现「有问无答」的残缺问。 */
    public static final int MAX_ASK_OPTIONS = 3;

    private final HitlTimeouts timeouts;
    private final HitlApprovalStore approvalStore;
    private final HitlAskService askService;
    private final HitlPlanService planService;

    public HitlDecisionService(ConfigService configService,
                               ToolApprovalMapper toolApprovalMapper,
                               ToolRegistry toolRegistry,
                               SessionLiveHub sessionLiveHub,
                               SessionService sessionService) {
        this.timeouts = new HitlTimeouts(configService);
        HitlPendingRegistry registry = new HitlPendingRegistry();
        this.approvalStore = new HitlApprovalStore(toolApprovalMapper, toolRegistry, registry, timeouts,
                sessionLiveHub, sessionService);
        this.askService = new HitlAskService(toolApprovalMapper, registry, timeouts);
        this.planService = new HitlPlanService(toolApprovalMapper, registry, timeouts, approvalStore);
    }

    // ==================== 挂起登记 ====================

    /**
     * 一张挂在等人裁决的卡的唤醒句柄。登记时给出，{@code close()} 即摘掉登记——
     * 等待方用 try-with-resources 包住等待段，就不会出现「解了 future 却漏摘登记」。
     *
     * @param future 等待方 {@code get(timeout)} 的那只 future；裁决侧 complete 它
     */
    public static final class WaitHandle<T> implements AutoCloseable {
        private final ConcurrentMap<String, ?> registry;
        private final String id;
        private final CompletableFuture<T> future;

        WaitHandle(ConcurrentMap<String, ?> registry, String id, CompletableFuture<T> future) {
            this.registry = registry;
            this.id = id;
            this.future = future;
        }

        public CompletableFuture<T> future() {
            return future;
        }

        @Override
        public void close() {
            registry.remove(id);
        }
    }

    /** 单版计划的用户裁决：approve=批准（plan 为批准版文本，可能沿 API 带过用户改稿）；
     *  reject=取消本轮（plan/feedback 均为 null）；revise=退回让模型按 feedback 重出下一版；
     *  supersede=用户带着修改意见继续对话（本版作废，新一轮会产出修改后的计划） */
    public record PlanDecision(boolean approved, String plan, String reviseFeedback, boolean superseded) {
        static PlanDecision approve(String plan) { return new PlanDecision(true, plan, null, false); }

        static PlanDecision reject() { return new PlanDecision(false, null, null, false); }

        static PlanDecision revise(String feedback) { return new PlanDecision(false, null, feedback, false); }

        static PlanDecision supersede() { return new PlanDecision(false, null, null, true); }
    }

    /** askUser 的单题内部表示（落库与下发的形状都从它派生，见 {@code askArgsJson} 与 {@code questionsPayload}）。
     *  {@code multi} 决定卡片是单选还是可勾选多项，<b>必须随题面一起过落库这一道</b>：刷新/换设备的卡片
     *  是从 {@code request_args} 还原的，这里少带一个字段，恢复出来的多选就会变成单选（勾第二个会把第一个顶掉）。 */
    public record QItem(String topic, String question, List<String> options, boolean multi) {
    }

    /** 工具审批挂起载荷（openApproval 的入参包）。 */
    public record ApprovalOpen(String approvalId, String sessionId, String userId, String turnId,
                               String toolName, String toolInput) {
    }

    /** 框架待办登记载荷：归属链（id/会话/用户/轮次/父链）+ 工具名与题面 + 「为什么问」。 */
    public record FrameworkPending(String id, String sessionId, String userId, String turnId,
                                   String toolName, String requestArgs,
                                   String parentSessionId, String parentTurnId, String reason) {
    }

    /** 计划卡裁决载荷：approved/revise/supersede 三开关 + 提交的正文与裁决人。 */
    public record PlanDecisionInput(String planApprovalId, boolean approved, String plan, boolean revise,
                                    boolean supersede, String uid) {
    }

    // ==================== 挂起 / 登记 / 框架待办 ====================

    /**
     * 挂起一张工具执行审批：落 PENDING 记录（审计与跨设备恢复的权威源）+ 登记唤醒句柄。
     * <p>落库失败只警告不阻塞——卡片看不见时用户无法裁决，但那根线程仍会在超时后自己收尾；
     * 反过来若因为审计写不进就不等，用户侧表现是「工具莫名其妙跑了」，更糟。
     */
    public WaitHandle<Boolean> openApproval(ApprovalOpen open) {
        return approvalStore.openApproval(open);
    }

    /**
     * 框架待办登记（载荷见 {@link FrameworkPending}）。reason 非空时 request_args 存成
     * {@code {approvalReason, args}}（列是 TEXT，不改表）；空 reason 与旧记录同形（裸 args），恢复侧两种都认。
     */
    public boolean recordFrameworkPending(FrameworkPending p) {
        return approvalStore.recordFrameworkPending(p);
    }

    /**
     * 工具审批的 request_args 两种形状都认：{@code {approvalReason, args}} 的包装（带理由的卡）
     * 或裸 args（旧记录、提问卡与计划卡不走这里）。
     *
     * @return {@code [args, reason]}；裸 args 的 reason 为空串，解析失败原样当 args（不吞内容）
     */
    static String[] splitApprovalRequestArgs(String stored) {
        return HitlApprovalStore.splitApprovalRequestArgs(stored);
    }

    /** 按 ID 取那条待办记录（框架恢复路径要用：归属会话/用户/轮次都只在这张表里）。不存在返回 null。 */
    public ToolApproval findApproval(String id) {
        return approvalStore.findApproval(id);
    }

    /**
     * 计划批准记录是它那一轮里的第几版（从 1 起）：同一轮内退回重出会落多条 planApproval，
     * 按创建时间顺序数。用于「调整自 vN」的血缘标；记录本身不属于计划卡或没有轮次时返回 1。
     */
    public int planVersionOf(String planApprovalId) {
        return approvalStore.planVersionOf(planApprovalId);
    }

    /** 框架待办被答复/裁决：把这一行落成终态（超时与忽略都不代答，只标状态）。 */
    public void resolveFrameworkPending(String id, String status, String uid, String answer) {
        approvalStore.resolveFrameworkPending(id, status, uid, answer);
    }

    /** 这条待办是否属于框架引擎且仍在等（恢复端点据此标 live，避免「卡片取回却没人能答」）。 */
    public Set<String> pendingIdsOf(String sessionId, String uid) {
        return approvalStore.pendingIdsOf(sessionId, uid);
    }

    /**
     * 同一根会话下、同一把工具仍挂着的其它审批卡（用于「本次会话都允许」时一并放行）。
     * <p>只认根会话与直接子代（团队/分支的 parent_session_id 落的就是根）；更深的嵌套下一次调用
     * 已经能读到根 grants，不再靠这张表推导。
     */
    public List<ToolApproval> pendingSameToolUnderRoot(String rootSessionId, String toolName,
                                                       String uid, String excludeId) {
        return approvalStore.pendingSameToolUnderRoot(rootSessionId, toolName, uid, excludeId);
    }

    /** 挂起一张 askUser 提问卡（一卡多问）：问题列表存 request_args，答案数组存 answer。 */
    public WaitHandle<String> openAsk(String askId, String sessionId, String userId, String turnId,
                                      List<QItem> questions) {
        return askService.openAsk(askId, sessionId, userId, turnId, questions);
    }

    /** 挂起一张执行计划批准卡：本版计划文本存 request_args，批准稿/修改意见存 answer。 */
    public WaitHandle<PlanDecision> openPlan(String planApprovalId, String sessionId, String userId, String turnId,
                                             String planDraft) {
        return planService.openPlan(planApprovalId, sessionId, userId, turnId, planDraft);
    }

    // ==================== 会话级终止（叫停 / 无观众宽限中止） ====================

    /**
     * 这一轮不再往下跑了：先把挂在人身上的卡片落成终态，再解开还在阻塞的等待。
     * <p><b>顺序不能倒</b>：{@code disposeSafe()} 会中断那根正阻塞在 {@code future.get()} 上的工具线程，
     * 它走的是 {@code InterruptedException} 分支——既不落库、其 {@code finally} 还要把挂起项从表里摘掉。
     * 放在掐流之后就变成对着空表落库，记录照旧停在 PENDING。
     * <p>落库都带「非 PENDING 即拒绝」的幂等闸，所以流水线线程随后那一次 TIMEOUT 写入自然落空，先到先得。
     * <p>不解开 future 的话，流水线线程会一直挂在 {@code future.get(timeout)} 上、会话互斥要等超时才释放
     * ——「停了还不能马上问下一句」。只解 future 不落库的话：{@code complete(false)} / {@code complete(reject())}
     * 让等待处的 {@code TimeoutException} 分支变成不可达，那条记录就一直停在 PENDING，审计看不出这一轮是谁停的。
     * <p>提问卡的答案留空：没答就是没答，不代答（与超时不代答同一条口径）。
     *
     * @param endReason {@code STOPPED}=用户叫停，{@code INTERRUPTED}=无观众宽限到点中止（审计要分得开这两种）
     */
    public void terminateSessionWaits(String sessionId, String endReason) {
        if (sessionId == null){ return; }
        int written = approvalStore.markApprovalsTerminal(sessionId, endReason);
        written += askService.markAsksTerminal(sessionId, endReason);
        written += planService.markPlansTerminal(sessionId, endReason);
        if (written > 0) {
            log.info("[HITL] 人在回路卡片随本轮收尾落终态: session={} status={} 共 {} 条", sessionId, endReason, written);
        }
        approvalStore.releaseSessionWaits(sessionId);
        askService.releaseAsks(sessionId, endReason);
        planService.releasePlans(sessionId);
    }

    // ==================== 等待窗口（卡片倒计时与后端阻塞超时同源） ====================

    /** 审批等待上限（chat.approvalTimeoutMs，默认 120s；阻塞工具调用线程，必须有界） */
    public long approvalTimeoutMs() {
        return timeouts.approvalTimeoutMs();
    }

    /** askUser 提问卡等待上限（一卡多问需人工逐题作答，比工具审批宽）：默认 10 分钟，
     *  平台可调（chat.askTimeoutMs）。提问已落库且等待期间断线不中止本轮，所以窗口可以给到分钟级；
     *  前端倒计时取 SSE 下发的 timeoutMs、跨设备恢复取 DB 的 created_at + 本值，两处口径必须同源。 */
    public long askTimeoutMs() {
        return timeouts.askTimeoutMs();
    }

    /** 计划批准等待上限（chat.planTimeoutMs，默认 10 分钟，与 askUser 提问卡同级的人工等待） */
    public long planTimeoutMs() {
        return timeouts.planTimeoutMs();
    }

    // ==================== 工具执行审批 ====================

    /**
     * 从通知恢复审批卡：按 id 取审批记录（仅本人可查；不存在/非本人/已失效返回 null）。
     * 用于用户点开 tool.approval 通知后，在会话内重建审批卡——刷新丢失的 SSE 卡据此补回。
     */
    public ToolApproval getApproval(String approvalId, String uid) {
        return approvalStore.getApproval(approvalId, uid);
    }

    /** 同 {@link #getApproval} 的对外视图（深链恢复端点用，不把实体交给 Controller）。 */
    public HitlApprovalRecordVo getApprovalView(String approvalId, String uid) {
        return approvalStore.getApprovalView(approvalId, uid);
    }

    /**
     * 用户裁决工具审批：仅发起该轮问答的用户本人可批（uid 比对，内存态与 DB 双重校验）；
     * 内存态丢失（进程重启/已超时）时仍可更新 DB 审计记录（幂等），但无法唤醒已死的工具线程。
     */
    public boolean resolveApproval(String approvalId, boolean approved, String uid) {
        return approvalStore.resolveApproval(approvalId, approved, uid);
    }

    /** 更新审批记录为终态（幂等：已非 PENDING 直接返回 false；uid 不匹配拒绝）。best-effort 不抛 */
    public boolean markApprovalResolved(String approvalId, String status, String uid) {
        return approvalStore.markApprovalResolved(approvalId, status, uid);
    }

    /**
     * 待批准的工具执行审批列表（与 {@link #listPendingAsks}、{@code /plan-approval/pending} 同一套恢复口径）：
     * 按会话取本人名下仍是 PENDING 的审批记录（排除提问卡与计划卡共用的那两类 tool_name）。
     * <p>为什么必须有这条：审批卡此前只有「实时 SSE 下发」和「知道 approvalId 才能查」两条路，
     * 于是刷新或换设备接回这一轮时，<b>正卡在「等你批准执行」上的那一张完全看不见</b>——而这一轮又豁免
     * 断线宽限、会一直等下去，用户读到的就是「智能体莫名其妙不动了」。铃铛深链能救，但前提是他去点了铃铛。
     * <p>{@code live=false} 同提问卡语义：记录还在但唤醒句柄已不在（进程重启/多副本挂在别的实例），
     * 批准送不回模型，前端按已失效处理而不是给一个静默失败的按钮。
     */
    public List<HitlToolApprovalVo> listPendingApprovals(String sessionId, String uid) {
        return approvalStore.listPendingApprovals(sessionId, uid);
    }

    /**
     * 这条会话还挂着的交互里，最长的一档还剩多少毫秒（0=没有）。
     * <p>分支轮超时判断用：有人正在等答复时不要把子轮提前杀掉，让它按自己的预算收口；
     * 三类卡窗口不同，按工具名分别取。
     */
    public long pendingInteractionRemainingMs(String sessionId, String uid) {
        return approvalStore.pendingInteractionRemainingMs(sessionId, uid);
    }

    /**
     * 启动期清理遗留 PENDING（进程重启后内存态丢失，DB 中超时未裁决的记录置 TIMEOUT，避免审计永久挂起）。
     * <p><b>必须按卡种分窗口</b>：三张卡的等待预算差 5 倍（工具审批 120s，提问卡与计划卡各 10 分钟）。
     */
    @PostConstruct
    public void purgeStaleApprovals() {
        approvalStore.purgeStaleApprovals();
    }

    /**
     * 恢复端点就地收口：把已无唤醒句柄的 PENDING 行落成终态（DB 级，按 id 批量）。
     * 只更新仍是 PENDING 的行；返回实际落终态的行数。
     */
    public int markPendingTerminal(List<String> ids, String status) {
        return approvalStore.markPendingTerminal(ids, status);
    }

    // ==================== askUser 提问卡 ====================

    /**
     * 用户回答智能体提问：仅发起该轮问答的用户本人可答（uid 比对，内存态与 DB 双重校验，
     * 与工具审批同口径）。
     * <p>提问卡已落库、等待期间断线不中止本轮，所以刷新页面或换设备后按 {@link #listPendingAsks}
     * 取回卡片仍能把答案送到那根还阻塞着的工具线程。返回 false 表示这次作答没能送达（记录不存在/
     * 非本人/已收尾，或唤醒句柄已随进程重启消失），调用方据此提示用户。
     */
    public boolean resolveAsk(String askId, List<String> answers, String uid) {
        return askService.resolveAsk(askId, answers, uid);
    }

    /**
     * 用户忽略提问（提问面板「忽略」按钮）：不作答，立刻让本轮带着「用户没答这一题」继续推进
     * ——与超时同一语义的提前触发，都不替用户选答案。审计记 TIMEOUT + 空答案（用户确实做了「跳过」动作）。
     */
    public boolean resolveAskIgnore(String askId, String uid) {
        return askService.resolveAskIgnore(askId, uid);
    }

    /**
     * 待答提问列表（卡片持久化后的恢复入口）：按会话取本人名下仍是 PENDING 的 askUser 记录，
     * 供前端在会话加载/切换、或点开 tool.ask 通知进入会话时重建提问卡。
     * <p>{@code live=false} 表示卡片还在但唤醒句柄已不在（进程重启；多副本下也可能是那轮挂在别的实例），
     * 此时作答送不到模型，前端按「本轮已结束」提示而不是给一个静默失败的输入框。
     * 倒计时以 DB 的 {@code createdAt} + 当前窗口换算，与后端阻塞超时同源。
     */
    public List<HitlAskCardVo> listPendingAsks(String sessionId, String uid) {
        return askService.listPendingAsks(sessionId, uid);
    }

    /**
     * 按会话列待答提问卡，<b>不比对 user_id</b>。
     * <p>免登录分享链路的提问卡行记的是<b>发布者</b> uid（游客轮按发布者身份装载检索与默认模型，
     * 见 {@code ShareController.chat} 的 {@code .userId(owner.getUid())}），所以游客侧没法按 uid 认归属——
     * 那会把 `share-visitor:{id}` 一律挡在门外，卡片刷新后就再也取不回来。
     * <p>调用方<b>必须</b>先自行确认「这个会话属于这个访客」（{@code sessionService.assertOwned}），
     * 与游客侧 stop / feedback / chat-run 三个端点同一套两跳判据。
     */
    public List<HitlAskCardVo> listPendingAsksForSession(String sessionId) {
        return askService.listPendingAsksForSession(sessionId);
    }

    /** 更新提问记录为终态（幂等：已非 PENDING 直接返回 false；uid 不匹配拒绝；answer 可空）。best-effort 不抛 */
    public boolean markAskResolved(String askId, String status, String answer, String uid) {
        return askService.markAskResolved(askId, status, answer, uid);
    }

    /**
     * 提问卡前台等待到点：落 {@code CONTINUED}——<b>不是终态</b>，卡片仍可答。
     * <p>与 {@code TIMEOUT} 的区别就是 DSH 那条「超时是 pending，不是跳过」：模型收到的是
     * 「问题仍可答」的说明，用户回来作答时答案作为一条新的用户消息送进会话，而不是回灌那次工具调用。
     * {@code resolvedAt} 留空：这张卡还没被裁决。
     */
    public boolean markAskContinued(String askId, String notice) {
        return askService.markAskContinued(askId, notice);
    }

    /**
     * 迟到作答：把 {@code CONTINUED} 那张卡收尾。答案只入审计——模型侧由客户端把整批答案
     * 作为一条用户消息 steer 进会话（DSH 的 {@code answer_to_pending_question}）。
     * <p>没有「忽略」这一档：DSH 里跳过就是<b>空答案的那一题</b>，仍是一批作答，不是另一个人工动作。
     *
     * @return true = 这一行确实被本次收尾；false = 不存在/非本人/不是 CONTINUED（重复提交天然幂等）
     */
    public boolean closeContinuedAsk(String askId, String uid, List<String> answers) {
        return askService.closeContinuedAsk(askId, uid, answers);
    }

    /**
     * 组装批量答案：未作答的问题<b>不替用户选</b>——把「这一题没答」如实回给模型，让它基于已有
     * 信息自行推进或在正文里请用户回复。此前按推荐项（options[0]）代答：即便附了「并非用户亲自选择」
     * 的注脚，模型转述时仍会把默认决策讲成用户亲选，且业界（Claude Code 到期取消、Cursor 上报 skip）
     * 都没有「超时即替人选第一项」这一档。
     * 落库 answer 列（TEXT），返回工具结果文本（单问退化为纯文本，多问为 JSON 数组字符串，与问题下标对齐）。
     */
    public String buildCombinedAnswer(String askId, String uid, List<QItem> qs,
                                      List<String> userAnswers, String mode) {
        return askService.buildCombinedAnswer(askId, uid, qs, userAnswers, mode);
    }

    /** 从落库 request_args 还原问题列表（{questions:[{topic?,question,options}]}）。
     *  {@code multi} 走 {@code getBooleanValue}：缺字段与显式 false 都是单选。 */
    public List<QItem> parseQuestions(String argsJson) {
        return askService.parseQuestions(argsJson);
    }

    /** questions → request_args JSON（TEXT 列，放宽到 8000 字符防多问题截断） */
    public String askArgsJson(List<QItem> qs) {
        return askService.askArgsJson(qs);
    }

    /** questions → SSE/待答列表用的 Map 数组（与落库同源） */
    public List<HitlAskQuestionVo> questionsPayload(List<QItem> qs) {
        return askService.questionsPayload(qs);
    }

    // ==================== 执行计划批准卡 ====================

    /** 从落库 request_args 还原模型原稿计划（批准未带编辑稿时回退用） */
    public String parsePlanDraft(String argsJson) {
        return planService.parsePlanDraft(argsJson);
    }

    /**
     * 用户裁决执行计划（计划模式）：仅发起本轮问答的用户本人可裁决（uid 比对，与工具审批同口径）。
     * revise=true 为退回重出（plan=用户的修改意见/改稿，同一轮内模型产出下一版，可反复）；
     * supersede=true 为「继续对话」（用户带着修改意见继续对话，本版作废，新一轮按意见重做计划）；
     * approved=false 为拒绝（整轮终止）；approved=true 时 plan 为用户（可能编辑过的）批准版计划，
     * 空串回落模型原稿。返回 false 表示裁决没能送达（记录不存在/非本人/已收尾/句柄随进程重启消失）。
     */
    public boolean resolvePlanApproval(PlanDecisionInput d) {
        return planService.resolvePlanApproval(d);
    }

    /**
     * 待批准计划列表（卡片持久化后的恢复入口）：按会话取本人名下仍挂在「上一轮计划」上的记录，
     * 供前端在会话加载/切换、或点开计划通知进入会话时重建批准卡。
     * <p>版本链重建：自最新记录往前，直到遇到两版之间的终态（APPROVED/REJECTED/TIMEOUT）为止——
     * 这一串 PENDING/REVISED 就是本轮（同一轮内退回重出）的计划各版；链尾不是 PENDING 说明正在重出中，不重建。
     * 返回 items：最新一条（含 {@code planApprovalId/plan/timeoutMs/remainingMs/createdAt/expired/live}）
     * 加 {@code versions:[{plan,feedback}]} 版本链；{@code live=false} 表示唤醒句柄已不在
     * （进程重启/多副本），批准送不到模型，前端按「本轮已结束」提示。
     */
    public List<HitlPlanCardVo> listPendingPlans(String sessionId, String uid) {
        return planService.listPendingPlans(sessionId, uid);
    }

    /**
     * 按会话列待批计划卡，<b>不比对 user_id</b>。与 {@link #listPendingAsksForSession} 同因：
     * 免登录分享链路的卡片行记的是发布者 uid，游客侧按 uid 过滤永远取不回卡片。
     * 调用方必须先自行确认会话归属（ShareController 走 assertOwned(sessionId, visitorUid)）。
     */
    public List<HitlPlanCardVo> listPendingPlansForSession(String sessionId) {
        return planService.listPendingPlansForSession(sessionId);
    }
}
