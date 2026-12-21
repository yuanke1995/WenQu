package com.wenqu.ai.agent.subagent;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.agents.ArtifactService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.document.DocumentMetaCache;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.agent.hitl.HitlDecisionService;
import com.wenqu.ai.service.session.SessionEventService;

/**
 * 子智能体分支的簿记：派一支、收一支的回报、
 * 把子轮用过的引用与图片回填进父轮编号表、给下一层准备继承用的父轮上下文。
 * <p><b>「跑一整轮」仍然是交进来的函数</b>（{@link TurnRunner}）。分支是一条完整的问答轮，
 * 而流水线还在问答服务里——注入进来就是运行时候选之间的一根环。
 * 一族能不能做成 bean，看它要不要回头调用问答入口；子调用通道不需要，所以它是 bean；
 * 这一族需要，所以只有簿记搬得动。
 * <p>回填为什么要在这里做而不能在编排处做：编排那一刻父轮的编号还没定稿，先编必撞号。
 * 范围外的那几块只摘编号不注册——库范围是能力边界，不能因为「分支跑在另一个会话里」绕过去。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class SubAgentBranchRuntime {

    /** 跑一整轮的口子：由问答侧按轮传入（通常是 {@code ChatService::chat}） */
    public interface TurnRunner {
        void run(ChatCommand cmd, SseEmitter sink);
    }

    private final ConfigService configService;
    private final SessionService sessionService;
    private final ArtifactService artifactService;
    private final DocumentMetaCache documentMetaCache;
    private final ChatRunRuntime runtime;
    private final FrameworkSessions frameworkSessions;
    private final HitlDecisionService hitl;
    private final SessionEventService sessionEventService;

    /** 运行视角：随账本落库的关键帧类型。tool_output 只直播不落库——终态工具卡已带 result。 */
    private static final Set<String> RUN_FRAME_TYPES = Set.of(
            "tool_status", "retrieved", "artifact", "warn", "approval_required", "ask_user");
    /**
     * 帧缓冲上限（条数）：回放要的是「哪一步干了什么」，不是流水账全文。帧内容<b>不设上限</b>——
     * 帧与直播同源（toolCard 那份，result 在源头已按平台口径截到 2000 字符），这里若再按字符砍一刀，
     * 会把转义串拦腰砍断，落进账本的帧就成了非法 JSON。整包超限由 {@code writeRunLedger} 的闸兜住——
     * 只整帧丢弃、不砍半截。
     */
    private static final int RUN_FRAME_MAX = 240;

    /** 父会话 → 正在跑的分支：父轮结束或强制同步超时要能精确叫停并收口待办。 */
    private final java.util.concurrent.ConcurrentHashMap<String, java.util.Set<BranchHandle>> branches =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 一支正在跑的分支（叫停所需的最小身份） */
    private record BranchHandle(String childSession, String userId, CollectingSseEmitter sink) {
    }

    /**
     * 这一轮派出去、跑完后<b>保留</b>的子会话。
     * <p>以前分支一结束就删：续问只能重建一条失忆的子轮，审批放行也跟着一条临时会话一起消失。
     * 现在保留到父轮收尾再统一回收，同一轮内的 agent_send 能续上下文；团队成员的持久会话不删。
     */
    private record ChildSession(String sessionId, String userId, boolean teamMode) {
    }

    private final java.util.Map<String, java.util.Set<ChildSession>> childSessions =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 后台轮直播台（可选）：挂上之后分支的<b>正文 token 与思考</b>也能被父轮接走——
     * {@code forwardProcess} 那份白名单刻意不含增量（它服务的是"父轮卡片上的步骤"），
     * 而直播台服务的是"这一支正在写什么"，两者不是一回事。为 null 时行为与改造前逐字相同。
     */
    private volatile com.wenqu.ai.agentx.team.TeamMemberLiveFeed liveFeed;

    public SubAgentBranchRuntime(ConfigService configService,
                                SessionService sessionService,
                                ArtifactService artifactService,
                                DocumentMetaCache documentMetaCache,
                                ChatRunRuntime runtime,
                                com.wenqu.ai.agentx.FrameworkSessions frameworkSessions,
                                com.wenqu.ai.agent.hitl.HitlDecisionService hitl,
                                SessionEventService sessionEventService) {
        this.configService = configService;
        this.sessionService = sessionService;
        this.artifactService = artifactService;
        this.documentMetaCache = documentMetaCache;
        this.runtime = runtime;
        this.frameworkSessions = frameworkSessions;
        this.hitl = hitl;
        this.sessionEventService = sessionEventService;
    }

    /** 装配期绑定直播台（启动期一次；不绑也能跑，只是子轮正文不上翻）。 */
    public void bindLiveFeed(com.wenqu.ai.agentx.team.TeamMemberLiveFeed feed) {
        this.liveFeed = feed;
    }

    /**
     * 子助手强制同步等待秒数：框架 ctx（{@code FrameworkSessions}）与分支自身收口共用这一份。
     * <p>同步等待上限为平台常量（{@code ConfigDefaults.AGENT_SPAWN_SYNC_TIMEOUT_SECONDS}，
     * 0=自动：取 max(咨询预算, 审批预算) + 60s，夹在 [60, 600]（框架上限）。
     */
    public static int spawnSyncTimeoutSeconds(ConfigService configService) {
        int configured = ConfigDefaults.AGENT_SPAWN_SYNC_TIMEOUT_SECONDS;
        if (configured > 0){ return Math.min(600, Math.max(30, configured)); }
        long budget = Math.max((long) ConfigDefaults.AGENT_CONSULT_TIMEOUT_MS,
                configService.getLong("chat.approvalTimeoutMs", 600_000L));
        return (int) Math.min(600L, Math.max(60L, budget / 1000L + 60L));
    }

    public BranchRunner branchRunner(TurnRunner turn, String parentSessionId, String parentTurnId, String userId,
                                     boolean guestMode, boolean apiKey, SseEmitter parentEmitter) {
        return branchRunner(turn, parentSessionId, parentTurnId, userId, guestMode, apiKey, parentEmitter, null, null);
    }

    /**
     * 带父轮审批档位与来源的版本：{@code inheritedApprovalMode} 供子轮「未显式设置才继承」，
     * {@code source} 让子轮沿用父轮发起方身份（无观众链路 fail-closed 的判据）。
     */
    public BranchRunner branchRunner(TurnRunner turn, String parentSessionId, String parentTurnId, String userId,
                                     boolean guestMode, boolean apiKey, SseEmitter parentEmitter,
                                     String inheritedApprovalMode, String source) {
        return branchRunner(turn, parentSessionId, parentTurnId, userId, guestMode, apiKey, parentEmitter,
                inheritedApprovalMode, source, null);
    }

    /**
     * 带「子轮正文上翻」入口的版本。
     *
     * @param intoText 子会话 id → 订阅其直播帧（父轮卡片据此刻画出这一支正在写的正文）。
     *                 返回的是取消订阅句柄；null=不订阅（本轮不需要正文直播）
     */
    public BranchRunner branchRunner(TurnRunner turn, String parentSessionId, String parentTurnId, String userId,
                                     boolean guestMode, boolean apiKey, SseEmitter parentEmitter,
                                     String inheritedApprovalMode, String source,
                                     java.util.function.Function<String, Runnable> intoText) {
        return req -> {
            long start = System.currentTimeMillis();
            String childSession = null;
            // 先占位：拿到 childSession 之后才知道往哪个直播台抄，所以这里声明成变量、在开台那一刻换成直播版
            CollectingSseEmitter sink = new CollectingSseEmitter();
            // 干活视角的逐步记录：转发帧里每张终态工具卡顺手留一份摘要（名字/中文名/单步耗时/成败），
            // 随 BranchReport 进 subChat 落库——刷新后卡片上那条「执行过程」时间线的真身就是它。
            // 直播那份靠同一条转发流（subagent_step），两处同源，天然同构。
            List<Map<String, Object>> workSteps = java.util.Collections.synchronizedList(new ArrayList<>());
            java.util.Set<String> seenStepKeys = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
            // 分支的实时过程：父轮卡片只靠「跑了 N 步工具」这个事后计数，一支跑两三分钟时用户
            // 对着一个静止的数字等；这里把它自己那几路过程事件原样转给父轮通道，
            // 事件名换成 subagent_step、带上分支序号，前端归到对应那一行下面（不重组协议、不改内容）。
            // 实时步骤不落库，刷新后看到的仍是步数与回报全文（终态步骤清单随 subChat.steps 落库）。
            final int branchIndex = Math.max(0, req.branchIndex());
            final boolean[] first = {false};
            // 运行视角的回放采集：转发过来的关键帧顺手留一份，收束时随账本整批落一条。
            // 同一帧可能经两条路各到一遍（SSE 直发 + 总线扇出，与 workSteps 同款雷），按类型+内容前缀去重。
            List<Map<String, Object>> runFrames = java.util.Collections.synchronizedList(new ArrayList<>());
            java.util.Set<String> seenRunKeys = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
            sink.forwardProcess((type, content) -> {
                if (RUN_FRAME_TYPES.contains(type) && runFrames.size() < RUN_FRAME_MAX) {
                    String c = content == null ? "" : content;
                    String runKey = type + "|" + c.substring(0, Math.min(200, c.length()));
                    if (seenRunKeys.add(runKey)) {
                        Map<String, Object> f = new LinkedHashMap<>();
                        f.put("t", type);
                        f.put("c", c);
                        runFrames.add(f);
                    }
                }
                // 审批卡上翻：子轮没有观众，这张卡只有转给父轮才有人批。
                // 载荷原样保留（approvalId/tool/args/timeoutMs），只补来源与提示；前端卡片读这些字段。
                if ("approval_required".equals(type)) {
                    String enriched = enrichApprovalCard(content, req.childAgentName());
                    boolean sentToParent = runtime.sendSseEvent(parentEmitter, "approval_required", enriched,
                            parentSessionId);
                    log.info("[SUBAGENT] 分支审批卡已上翻：branch={} agent={} 父轮接收={} session={}",
                            branchIndex, req.childAgentName(), sentToParent, parentSessionId);
                    return;
                }
                Map<String, Object> step = new LinkedHashMap<>();
                step.put("i", branchIndex);
                step.put("agent", req.childAgentName());
                step.put("type", type);
                step.put("content", content == null ? "" : content);
                boolean sent = runtime.sendSseEvent(parentEmitter, "subagent_step", JSON.toJSONString(step),
                        parentSessionId);
                if (!first[0]) {
                    // 只在首帧留一行：接通与否是"这一支有没有实时过程"的分水岭，而静默失败最难查
                    first[0] = true;
                    log.info("[SUBAGENT] 分支实时过程首帧：branch={} type={} 父轮接收={} session={}",
                            branchIndex, type, sent, parentSessionId);
                }
                // 干活视角采步：只认终态帧（start 那张卡在前端直播里自己会转圈）；
                // toolCard 现在带 denied 第三态，时间线据此区分「被挡下」与「跑完了」。
                // 同一次调用的帧可能经两条路各到一遍（SSE 直发 + 总线扇出）——
                // 按 name+startedAtMs 去重，同一把工具只进时间线一次
                if ("tool_status".equals(type) && workSteps.size() < BranchReport.MAX_STEPS) {
                    try {
                        com.alibaba.fastjson2.JSONObject tc =
                                com.alibaba.fastjson2.JSON.parseObject(String.valueOf(content == null ? "" : content));
                        String st = tc == null ? null : tc.getString("status");
                        if (tc != null && tc.getString("name") != null
                                && ("done".equals(st) || "error".equals(st) || "denied".equals(st))) {
                            String stepKey = tc.getString("name") + "#" + tc.getLongValue("startedAtMs");
                            if (seenStepKeys.add(stepKey)) {
                                Map<String, Object> one = new LinkedHashMap<>();
                                one.put("n", tc.getString("name"));
                                if (tc.getString("label") != null){ one.put("l", tc.getString("label")); }
                                long ms = tc.getLongValue("elapsedMs");
                                if (ms > 0){ one.put("ms", ms); }
                                // 被挡下是独立一格：时间线上显示「被挡下」，不与「跑成了」混在一起
                                if (tc.getBooleanValue("denied") || "denied".equals(st)){ one.put("d", true); }
                                one.put("s", "error".equals(st) ? "error" : "done");
                                workSteps.add(one);
                            }
                        }
                    } catch (Exception ignore) {
                        // 采不上一步不影响正路：时间线少一行比分支报失败强
                    }
                }
            });
            BranchHandle handle = null;
            String liveSid = null;
            Runnable untap = null;
            com.wenqu.ai.agentx.team.TeamMemberLiveFeed live = liveFeed;
            try {
                childSession = childSessionFor(req);
                if (req.conversation() != null){ req.conversation().childSessionId(childSession); }
                if (req.teamMode() && teamService() != null) {
                    teamService().markRunning(childSession);
                }
                if (req.teamMode() && teamGateway != null) {
                    String rootId = req.teamRootSessionId() == null ? req.parentSessionId() : req.teamRootSessionId();
                    String rosterName = (req.memberName() == null || req.memberName().isBlank())
                            ? req.childAgentName() : req.memberName();
                    teamGateway.addMember(rootId, rosterName, req.childAgentId(), childSession);
                }
                handle = new BranchHandle(childSession, req.userId(), sink);
                registerBranch(parentSessionId, handle);
                String question = req.question();
                // 未读团队消息的注入交给框架 InboxMiddleware（MessageBus 收件箱在模型步前 drain），
                // 不再从自研事件账本读 team_message。
                // 子轮正文直播：分支轮同样是 headless 轮，父轮的 forwardProcess 白名单刻意不含
                // token/thinking（那是「步骤」不是「正文」）。这里开一条直播台并把通道包一层抄送，
                // 父轮用 ChatRunBus.tap 就能拿到它逐字写出来的正文——与成员会话页同一套实现。
                // TurnRunner 的出口就是这条收集型 emitter：直播开台后它自动抄送（见 CollectingSseEmitter 的 tap），
                // 不需要在这里换通道类型——换了反而要改 TurnRunner 契约。
                if (live != null) {
                    // lambda 只能捕获 effectively final：childSession 在上面被赋值过，这里取一份 final 别名
                    final String liveSession = childSession;
                    live.open(liveSession);
                    liveSid = liveSession;
                    // 把这个出口的每一帧都抄给直播台：TurnRunner 的契约钉死 SseEmitter（换通道类型要改接口），
                    // 而 CollectingSseEmitter 本来就有「全帧转发口」——复用它，不新增子类也不替换 sink。
                    // 抄送目标是 childSession，所以只能在这里装（上面才刚算出来）。
                    sink.forwardAllFrames((type, raw) -> {
                        try {
                            com.wenqu.ai.engine.RunEventType kind =
                                    com.wenqu.ai.engine.RunEventType.bySseName(type);
                            if (kind == null){ return; }
                            int at = raw == null ? -1 : raw.indexOf("data:");
                            if (at < 0){ return; }
                            com.alibaba.fastjson2.JSONObject o = com.alibaba.fastjson2.JSON.parseObject(
                                    raw.substring(at + 5).trim());
                            if (o == null){ return; }
                            live.relay(liveSession,
                                    com.wenqu.ai.engine.RunEvent.of(kind, o.getString("content"), false));
                        } catch (RuntimeException ignored) {
                            // 单帧抄送失败不影响这一轮：观众少一帧，落库与收尾一切照旧
                        }
                    });
                    // 父轮卡片订阅这一支的正文：开台必须在订阅之前（订阅时先回 snapshot，
                    // 否则开头那几帧会落在订阅之前，卡片上看到的是半截话）
                    if (intoText != null) {
                        try {
                            untap = intoText.apply(liveSession);
                        } catch (RuntimeException e) {
                            log.warn("[SUBAGENT] 子轮正文订阅失败（退化为只有步骤上翻）session={}: {}",
                                    childSession, e.toString());
                        }
                    }
                }
                turn.run(ChatCommand.builder()
                        .sessionId(childSession)
                        .question(question)
                        .userId(req.userId())
                        .userImages(List.of())
                        .attachments(List.of())
                        .skills(List.of())
                        .agentId(req.childAgentId())
                        .modelOverride(req.modelRef())
                        .guestMode(guestMode)
                        // 子轮继承父轮的 API Key 收窄口径：否则 Key 派一支子智能体就能重新拿到文件/命令工具
                        .apiKey(apiKey)
                        .subagentDepth(req.depth())
                        .parentBrief(req.parentBrief())
                        .parentSessionId(req.parentSessionId())
                        .parentTurnId(parentTurnId)
                        .rootSessionId(rootFor(req))
                        // 「父 ∪ 子」口径的父侧：父轮本轮的库级墙原样带进子轮的范围解析
                        .parentScopeKbIds(req.parentScopeKbIds() == null
                                ? null : List.copyOf(req.parentScopeKbIds()))
                        .inheritedApprovalMode(inheritedApprovalMode)
                        .source(source)
                        // 团队模式：成员跑在持久 team 会话里，带成员身份与根 id
                        .teamMode(req.teamMode())
                        .memberSessionId(req.teamMode() ? childSession : null)
                        .memberName(req.memberName())
                        .teamRootSessionId(req.teamMode()
                                ? (req.teamRootSessionId() == null ? req.parentSessionId() : req.teamRootSessionId())
                                : null)
                        .build(), sink);
                // 强制同步时父轮会一直等到这里返回。分支必须在 force_sync 截止前收口（留 5s 让回报送达），
                // 否则会出现「父轮报同步超时、子轮还在跑」的孤儿。没有开强制同步时不做这道硬截止。
                long forceSyncMs = ConfigDefaults.AGENT_SPAWN_FORCE_SYNC
                        ? spawnSyncTimeoutSeconds(configService) * 1000L : 0L;
                long hardDeadline = forceSyncMs > 0 ? start + forceSyncMs - 5_000L : Long.MAX_VALUE;
                long firstWait = req.timeoutMs();
                if (hardDeadline != Long.MAX_VALUE) {
                    firstWait = Math.min(firstWait, Math.max(1_000L, hardDeadline - System.currentTimeMillis()));
                }
                boolean settled = sink.awaitDone(firstWait);
                if (!settled) {
                    // 有人正在等答复（审批/提问/计划）时不要先杀子轮：它卡在人的手上，
                    // 按那一类卡自己的剩余预算再等一段，让引擎先按 TIMEOUT 干净收口。
                    long remain = hitl.pendingInteractionRemainingMs(childSession, req.userId());
                    // 没有待交互也给 5s 收尾：子轮可能正在写 Timeout 终态，掐在同一毫秒会把收口截断
                    long grace = remain > 0 ? remain + 60_000L : 5_000L;
                    if (hardDeadline != Long.MAX_VALUE) {
                        grace = Math.min(grace, Math.max(0L, hardDeadline - System.currentTimeMillis()));
                    }
                    if (grace > 0) {
                        log.info("[SUBAGENT] 超时宽限 {}ms（待交互剩余 {}ms）: session={}", grace, remain, childSession);
                        settled = sink.awaitDone(grace);
                    }
                }
                if (!settled) {
                    // 超时必须把那一支叫停：它还在流水线里跑，而父轮已经不等它了。
                    // 不叫停的后果是"删了一条还在被写的会话"+"一条线程被派出去的任务占住"，
                    // 并发几轮之后问答池就被没人等的分支填满。
                    runtime.stopTurn(childSession, req.userId());
                    BranchReport rep = BranchReport.failed(BranchReport.TIMEOUT,
                            "分支超时（" + req.timeoutMs() / 1000 + " 秒）", System.currentTimeMillis() - start, workSteps);
                    writeRunLedger(req, rep, runFrames);
                    return rep;
                }
                if (sink.lastError() != null && !sink.lastError().isBlank()) {
                    BranchReport rep = BranchReport.failed(BranchReport.FAILED, sink.lastError(),
                            System.currentTimeMillis() - start, workSteps);
                    writeRunLedger(req, rep, runFrames);
                    return rep;
                }
                String answer = sink.answer() == null ? "" : sink.answer().strip();
                if (answer.isBlank()) {
                    BranchReport rep = BranchReport.failed(BranchReport.FAILED, "子智能体未产生回答",
                            System.currentTimeMillis() - start, workSteps);
                    writeRunLedger(req, rep, runFrames);
                    return rep;
                }
                // 子轮的引用/图片表是父轮续编编号的依据（done 载荷里那份是<b>已签名</b>的展示副本，
                // 存进回报前先把签名参数剥掉，回到与主链路一致的原始 URL）
                List<Map<String, Object>> childSources = new ArrayList<>();
                List<String> childImages = new ArrayList<>();
                int steps = 0;
                try {
                    // done 的 content 在 runtime.sendSseEvent 里是被当**字符串**再序列化一次的（外层 {"content":"{...}"}），
                    // 所以这里要解两层：直接 parseObject 会在内层引号处报 illegal input。
                    Object parsed = sink.donePayload() == null ? null
                            : com.alibaba.fastjson2.JSON.parse(sink.donePayload());
                    if (parsed instanceof String s){ parsed = com.alibaba.fastjson2.JSON.parse(s); }
                    com.alibaba.fastjson2.JSONObject done = parsed instanceof com.alibaba.fastjson2.JSONObject o
                            ? o : null;
                    if (done != null) {
                        com.alibaba.fastjson2.JSONArray ss = done.getJSONArray("sources");
                        if (ss != null) {
                            for (int i = 0; i < ss.size(); i++) {
                                com.alibaba.fastjson2.JSONObject o = ss.getJSONObject(i);
                                if (o == null){ continue; }
                                Map<String, Object> m = new LinkedHashMap<>(o);
                                m.put("images", rawUrlsOf(o.getList("images", String.class)));
                                childSources.add(m);
                            }
                        }
                        childImages = rawUrlsOf(done.getList("finalImages", String.class));
                        // 「这一支跑了 N 步工具」只数真执行过的：被守卫挡下的那几次工具体一次没跑，
                        // 按台账条数算会把"平台只让它试了 4 次"读成"它试了 8 次还没找到"
                        com.alibaba.fastjson2.JSONArray tc = done.getJSONArray("toolCalls");
                        if (tc != null) {
                            for (int i = 0; i < tc.size(); i++) {
                                com.alibaba.fastjson2.JSONObject o = tc.getJSONObject(i);
                                if (o != null && !o.getBooleanValue("denied")){ steps++; }
                            }
                            alignDeniedFlags(tc, workSteps);
                        }
                    }
                } catch (Exception e) {
                    log.warn("[SUBAGENT] 分支回报解析失败（正文照常带回，引用与图片不续编）: {}", e.getMessage());
                }
                // 产物收养：子轮交付的东西归到父会话，用户在父轮里就点得到（跑完即删的临时会话留不住它）
                List<String> artifactFiles = new ArrayList<>();
                // 干活视角的产物明细：url/大小/类型随卡落库，卡上的 chips 才点得开；
                // url 剥掉签名参数再存——落库的必须是稳定地址，带时效签名过期就是死链（与 images 同一口径）
                List<Map<String, Object>> artifactDetail = new ArrayList<>();
                try {
                    for (com.wenqu.ai.vo.artifact.ArtifactRowVo a
                            : artifactService.adoptFromSession(childSession, parentSessionId)) {
                        if (a.filename() != null){ artifactFiles.add(a.filename()); }
                        Map<String, Object> d = new LinkedHashMap<>();
                        d.put("f", a.filename());
                        // url 剥掉签名参数再存——落库的必须是稳定地址，带时效签名过期就是死链
                        if (a.url() != null) {
                            String us = a.url();
                            int q = us.indexOf('?');
                            d.put("u", q > 0 ? us.substring(0, q) : us);
                        }
                        if (a.size() != null){ d.put("s", a.size().longValue()); }
                        if (a.ext() != null && !a.ext().isBlank()){ d.put("e", a.ext()); }
                        artifactDetail.add(d);
                    }
                } catch (Exception e) {
                    log.warn("[SUBAGENT] 分支产物收养失败（回答仍有效，产物留在子会话）: {}", e.getMessage());
                }
                long ms = System.currentTimeMillis() - start;
                log.info("[SUBAGENT] 全循环分支完成 {}：正文 {}字 引用 {} 条 工具步 {} 产物 {} 个 耗时 {}ms",
                        req.describe(), answer.length(), childSources.size(), steps, artifactFiles.size(), ms);
                BranchReport rep = new BranchReport(BranchReport.DONE, answer, List.copyOf(childSources),
                        List.copyOf(childImages), steps, List.copyOf(workSteps),
                        List.copyOf(artifactFiles), List.copyOf(artifactDetail), ms, null);
                writeRunLedger(req, rep, runFrames);
                return rep;
            } catch (Exception e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                log.warn("[SUBAGENT] 全循环分支异常（按失败降级，不影响主链路）{}: {}",
                        req.describe(), cause.toString());
                BranchReport rep = BranchReport.failed(BranchReport.FAILED, cause.toString(),
                        System.currentTimeMillis() - start, workSteps);
                writeRunLedger(req, rep, runFrames);
                return rep;
            } finally {
                if (handle != null){ unregisterBranch(parentSessionId, handle); }
                if (untap != null) {
                    try { untap.run(); } catch (RuntimeException ignored) { /* 订阅已摘 */ }
                }
                // 直播收台：无论成功/失败/超时/异常，观众都要收到终帧，否则父轮卡片会一直转圈
                if (live != null && liveSid != null){ live.finish(liveSid, "子助手这一支已结束"); }
                // 子轮结束（正常/异常/被叫停）时还挂着的待办一律落 STOPPED：
                // 临时会话马上要删，PENDING 留着只会在父会话刷新时被重建出一张点了没反应的卡
                if (childSession != null) {
                    try {
                        frameworkSessions.markPendingTerminal(req.userId(), childSession, "STOPPED");
                    } catch (Exception ignored) {
                        // 收口失败不影响回答，下一次启动期清理会兜底
                    }
                }
                // 收集型通道不触发 onCompletion，登记必须主动清（否则整轮台账与断开表挂着引用）
                ChatRunRuntime.forgetSseChannel(sink);
                if (childSession != null && req.teamMode()) {
                    // 团队成员会话持久：不删，只回到 IDLE，等待下一次 team_send 唤醒
                    com.wenqu.ai.agent.team.AgentTeamService svc = teamService();
                    if (svc != null){ svc.markIdle(childSession); }
                }
                // 临时子会话不在分支结束时删：同一轮的 agent_send 要续用它的上下文，
                // 审批放行也按根会话生效。统一在父轮收尾时由 cleanupChildSessions 回收。
            }
        };
    }

    /** 延迟取团队服务，避免构造环（团队服务由问答侧装配）。 */
    private com.wenqu.ai.agent.team.AgentTeamService teamService() {
        return teamService;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private volatile com.wenqu.ai.agent.team.AgentTeamService teamService;

    /** 框架团队门面：团队成员创建后补一条名册（任务板/邮箱由框架 TeamClient 承担）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private volatile com.wenqu.ai.agentx.team.WenquTeamGateway teamGateway;

    /**
     * 运行视角的落库：这一支的关键帧流随收束写一条 {@code type=subagent} 账本事件，
     * 挂<b>父会话与父轮</b>——刷新/换设备后卡片上的「完整过程」从它懒取回放（与 subChat 快照互补：
     * 那份是≤20 步的摘要，这份是关键帧全量）。旁路纪律与账本一致：写失败只留一行 warn，不碰回报；
     * 成功且零帧（digest 支没有过程可看）不写，避免每轮多一条空行。
     */
    private void writeRunLedger(BranchRequest req, BranchReport report, List<Map<String, Object>> frames) {
        try {
            if (BranchReport.DONE.equals(report.status()) && frames.isEmpty()){ return; }
            List<Map<String, Object>> kept = new ArrayList<>(frames);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("agentId", req.childAgentId());
            payload.put("agentName", req.childAgentName());
            payload.put("question", req.question() == null ? "" : req.question());
            payload.put("status", report.status());
            if (report.error() != null && !report.error().isBlank()){ payload.put("error", report.error()); }
            payload.put("elapsedMs", report.elapsedMs());
            String json;
            while (true) {
                payload.put("frames", kept);
                json = JSON.toJSONString(payload);
                if (json.length() <= 190_000 || kept.size() <= 20){ break; }
                // 兜底截断：帧缓冲本就有 240 条的上限，走到这里说明 JSON 转义膨胀超了——
                // 砍较早的一半，最近的步骤对排障最有价值
                kept.subList(0, kept.size() / 2).clear();
            }
            sessionEventService.appendLarge(req.parentSessionId(), req.userId(), req.parentTurnId(), "subagent", json);
        } catch (Exception e) {
            log.warn("[SUBAGENT] 运行过程落账失败（不影响回报）: {} {}", req.describe(), e.getMessage());
        }
    }

    private void registerBranch(String parentSessionId, BranchHandle h) {
        branches.computeIfAbsent(parentSessionId,
                k -> java.util.concurrent.ConcurrentHashMap.newKeySet()).add(h);
    }

    private void unregisterBranch(String parentSessionId, BranchHandle h) {
        java.util.Set<BranchHandle> set = branches.get(parentSessionId);
        if (set == null){ return; }
        set.remove(h);
        if (set.isEmpty()){ branches.remove(parentSessionId, set); }
    }

    /** 父轮结束（正常/停止/异常）：这一轮派出去、还在跑的分支全部收口。 */
    public void cancelAll(String parentSessionId) {
        java.util.Set<BranchHandle> set = branches.get(parentSessionId);
        if (set == null){ return; }
        for (BranchHandle h : List.copyOf(set)){ cancelHandle(h, "父轮已结束"); }
    }

    private void cancelHandle(BranchHandle h, String reason) {
        try {
            h.sink().cancel(reason);
        } catch (Exception ignored) {
            // 通道已被收掉不影响下一步收口
        }
        try {
            frameworkSessions.markPendingTerminal(h.userId(), h.childSession(), "STOPPED");
        } catch (Exception ignored) {
            // 下一轮启动期清理会兜底
        }
        try {
            runtime.stopTurn(h.childSession(), h.userId());
        } catch (Exception e) {
            log.warn("[SUBAGENT] 叫停分支失败 session={}: {}", h.childSession(), e.getMessage());
        }
    }

    /** 展示层签名 URL → 原始 URL（与库内/上下文里存的那份同源，才能与主链路的编号表对上） */
    private static List<String> rawUrlsOf(List<String> urls) {
        if (urls == null){ return List.of(); }
        List<String> out = new ArrayList<>();
        for (String u : urls) {
            if (u == null || u.isBlank()){ continue; }
            int q = u.indexOf('?');
            out.add(q > 0 ? u.substring(0, q) : u);
        }
        return List.copyOf(out);
    }

    /**
     * 用子轮 done 载荷的 toolCalls（name + denied）对齐逐步记录：转发帧里的工具卡不带 denied，
     * 「被挡下」与「跑出错」在时间线上是两种话术；顺手补上转发漏采的步（排尾部，无耗时）。
     */
    private static void alignDeniedFlags(com.alibaba.fastjson2.JSONArray toolCalls,
                                         List<Map<String, Object>> workSteps) {
        if (toolCalls == null || toolCalls.isEmpty()){ return; }
        synchronized (workSteps) {
            for (int i = 0; i < toolCalls.size(); i++) {
                com.alibaba.fastjson2.JSONObject o = toolCalls.getJSONObject(i);
                if (o == null || o.getString("name") == null){ continue; }
                String name = o.getString("name");
                boolean denied = o.getBooleanValue("denied");
                boolean matched = false;
                for (Map<String, Object> s : workSteps) {
                    if (name.equals(s.get("n")) && !s.containsKey("d")) {
                        if (denied){ s.put("d", true); }
                        matched = true;
                        break;
                    }
                }
                if (!matched && !denied && workSteps.size() < BranchReport.MAX_STEPS) {
                    // 转发漏采的兜底：没有耗时与中文名，但比时间线上凭空少一步强
                    Map<String, Object> one = new LinkedHashMap<>();
                    one.put("n", name);
                    one.put("s", "done");
                    workSteps.add(one);
                }
            }
        }
    }

    /**
     * 这一支该跑在哪条子会话：同一句柄的第二次咨询续用第一次那条，否则新建。
     * <p>续用前按库验存（子轮可能已被回收/删除）；团队成员的持久会话按名册复用，跑完只回 IDLE。
     */
    private String childSessionFor(BranchRequest req) {
        String reuse = req.conversation() == null ? null : req.conversation().childSessionId();
        if (reuse != null && !reuse.isBlank()) {
            try {
                com.wenqu.ai.model.Session s = sessionService.sessionById(reuse);
                if (s != null && req.userId() != null && req.userId().equals(s.getUserId())) {
                    trackChild(req, reuse);
                    log.info("[SUBAGENT] 续用子会话: agent={} session={} parent={}",
                            req.childAgentName(), reuse, req.parentSessionId());
                    return reuse;
                }
            } catch (RuntimeException e) {
                log.debug("[SUBAGENT] 续用子会话校验失败，按新建处理 session={}: {}", reuse, e.getMessage());
            }
            log.info("[SUBAGENT] 续用目标已不存在，重建子会话: agent={} old={}",
                    req.childAgentName(), reuse);
        }
        String child;
        if (req.teamMode()) {
            child = sessionService.createTeamSession(req.userId(),
                    req.teamRootSessionId() == null ? req.parentSessionId() : req.teamRootSessionId(),
                    req.parentSessionId(),
                    // 名字兜底：memberName 为空时用子智能体名，绝不留空（否则面板只能显示 sessionId）
                    (req.memberName() == null || req.memberName().isBlank())
                            ? req.childAgentName() : req.memberName(),
                    req.childAgentId());
        } else {
            child = sessionService.createTempSession(req.userId());
            // 临时会话也要有父链：审批放行按根会话归集、嵌套派遣回溯都靠这两个字段。
            // 没有它，子会话自己会被当成根，放行就挂到一条下一次不再使用的临时会话上。
            sessionService.bindBranchLineage(child, req.parentSessionId(), rootFor(req));
        }
        trackChild(req, child);
        return child;
    }

    private String rootFor(BranchRequest req) {
        if (req.teamRootSessionId() != null && !req.teamRootSessionId().isBlank()) {
            return req.teamRootSessionId();
        }
        if (req.parentSessionId() != null) {
            try {
                com.wenqu.ai.model.Session parent = sessionService.sessionById(req.parentSessionId());
                if (parent != null && parent.getRootSessionId() != null
                        && !parent.getRootSessionId().isBlank()) {
                    return parent.getRootSessionId();
                }
            } catch (RuntimeException ignored) {
                // 父会话读不到就按它自身当根：至少不把放行挂到子会话自己头上
            }
        }
        return req.parentSessionId();
    }

    private void trackChild(BranchRequest req, String childSession) {
        if (childSession == null || childSession.isBlank()){ return; }
        childSessions.computeIfAbsent(req.parentSessionId(), k -> java.util.concurrent.ConcurrentHashMap.newKeySet())
                .add(new ChildSession(childSession, req.userId(), req.teamMode()));
    }

    /**
     * 父轮收尾：回收这一轮建出来的临时子会话（团队成员的持久会话只回 IDLE，不删）。
     * <p>延迟几秒再删：父轮收口时的 cancelAll 只是叫停，子轮可能还在写终态；立即删会把那一段截断。
     */
    public void cleanupChildSessions(String parentSessionId) {
        java.util.Set<ChildSession> set = parentSessionId == null ? null : childSessions.remove(parentSessionId);
        if (set == null || set.isEmpty()){ return; }
        java.util.List<ChildSession> temp = set.stream().filter(c -> !c.teamMode()).toList();
        if (temp.isEmpty()){ return; }
        java.util.concurrent.CompletableFuture.delayedExecutor(5, java.util.concurrent.TimeUnit.SECONDS)
                .execute(() -> {
                    for (ChildSession c : temp) {
                        // 5 秒内已经开启了新一轮（同一轮续问/紧接着的"继续"）：这一条还在用，留给下一次收尾。
                        if (runtime.turnIdOf(c.sessionId()) != null){ continue; }
                        try {
                            frameworkSessions.evictSession(c.userId(), c.sessionId());
                        } catch (RuntimeException ignored) {
                            // 实例可能早已回收
                        }
                        try {
                            sessionService.deleteSession(c.userId(), c.sessionId());
                        } catch (RuntimeException e) {
                            log.debug("[SUBAGENT] 临时子会话回收失败 session={}: {}", c.sessionId(), e.getMessage());
                        }
                    }
                });
    }

    /**
     * 子轮审批卡上翻前的加工：补来源（前端据此显示「主助手 / 子助手·名字」），其余字段原样保留。
     * <p>approvalId/tool/args/timeoutMs 不能改——父轮那张卡的裁决端点按 approvalId 找回子会话。
     */
    private static String enrichApprovalCard(String content, String agentName) {
        try {
            com.alibaba.fastjson2.JSONObject card =
                    com.alibaba.fastjson2.JSON.parseObject(content == null ? "" : content);
            if (card == null){ return content; }
            String name = agentName == null || agentName.isBlank() ? "子助手" : agentName;
            Map<String, Object> src = new LinkedHashMap<>();
            src.put("kind", "subagent");
            src.put("agent", name);
            card.put("subagent", src);
            String hint = card.getString("hint");
            String suffix = "来自「" + name + "」";
            card.put("hint", hint == null || hint.isBlank() ? suffix : hint + " · " + suffix);
            return com.alibaba.fastjson2.JSON.toJSONString(card);
        } catch (Exception e) {
            // 加不上来源不改变这张卡的语义：宁可少一个标签，也不能把审批号弄丢
            return content;
        }
    }
}

