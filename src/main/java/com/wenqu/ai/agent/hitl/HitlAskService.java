package com.wenqu.ai.agent.hitl;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.vo.hitl.HitlAskCardVo;
import com.wenqu.ai.vo.hitl.HitlAskQuestionVo;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * askUser 提问卡的挂起/恢复/裁决：落 DB、唤醒句柄登记、答案组装与待答列表。
 * 从 {@link HitlDecisionService} 拆出。
 */
@Slf4j
class HitlAskService {

    private static final int ASK_ARGS_MAX = 8000;

    private final ToolApprovalMapper toolApprovalMapper;
    private final HitlPendingRegistry registry;
    private final HitlTimeouts timeouts;

    HitlAskService(ToolApprovalMapper toolApprovalMapper, HitlPendingRegistry registry, HitlTimeouts timeouts) {
        this.toolApprovalMapper = toolApprovalMapper;
        this.registry = registry;
        this.timeouts = timeouts;
    }

    long askTimeoutMs() {
        return timeouts.askTimeoutMs();
    }

    /** 挂起一张 askUser 提问卡（一卡多问）：问题列表存 request_args，答案数组存 answer。 */
    HitlDecisionService.WaitHandle<String> openAsk(String askId, String sessionId, String userId, String turnId,
                                                   List<HitlDecisionService.QItem> questions) {
        CompletableFuture<String> future = new CompletableFuture<>();
        try {
            ToolApproval rec = new ToolApproval();
            rec.setId(askId);
            rec.setSessionId(sessionId);
            rec.setUserId(userId);
            rec.setTurnId(turnId);
            rec.setToolName("askUser");
            rec.setStatus("PENDING");
            rec.setRequestArgs(askArgsJson(questions));
            rec.setCreatedAt(LocalDateTime.now());
            toolApprovalMapper.insert(rec);
        } catch (Exception e) {
            log.warn("[ASK] 提问记录落库失败（不阻塞提问流程）: {}", e.getMessage());
        }
        registry.pendingAsks.put(askId, new HitlPendingRegistry.PendingAsk(sessionId, userId, future));
        return new HitlDecisionService.WaitHandle<>(registry.pendingAsks, askId, future);
    }

    /**
     * 用户回答智能体提问：仅发起该轮问答的用户本人可答（uid 比对，内存态与 DB 双重校验，
     * 与工具审批同口径）。
     * <p>提问卡已落库、等待期间断线不中止本轮，所以刷新页面或换设备后按 {@link #listPendingAsks}
     * 取回卡片仍能把答案送到那根还阻塞着的工具线程。返回 false 表示这次作答没能送达（记录不存在/
     * 非本人/已收尾，或唤醒句柄已随进程重启消失），调用方据此提示用户。
     */
    boolean resolveAsk(String askId, List<String> answers, String uid) {
        ToolApproval rec = loadPendingAsk(askId, uid, "答题人");
        if (rec == null){ return false; }
        List<HitlDecisionService.QItem> qs = parseQuestions(rec.getRequestArgs());
        if (qs.isEmpty()){ return false; }
        List<String> norm = answers == null ? List.of() : answers;
        HitlPendingRegistry.PendingAsk p = registry.pendingAsks.get(askId);
        if (p == null) {
            // 没有人真的在等这轮（进程重启过，或多副本下这轮挂在另一个实例上）：答案无处可送。
            // 记录置终态并把用户所答留进审计列，卡片因此从待答列表消失，不再误导成「答了就生效」
            markAskResolved(askId, "TIMEOUT", JSON.toJSONString(norm), uid);
            log.info("[ASK] 唤醒句柄已不在，本轮无法续跑: askId={} session={}", askId, rec.getSessionId());
            return false;
        }
        if (!uid.equals(p.userId())) {
            log.warn("[ASK] 答题人非本轮用户（内存），拒绝: askId={} by={}", askId, uid);
            return false;
        }
        String combined = buildCombinedAnswer(askId, uid, qs, norm, "APPROVED");
        return p.future().complete(combined);
    }

    /**
     * 用户忽略提问（提问面板「忽略」按钮）：不作答，立刻让本轮带着「用户没答这一题」继续推进
     * ——与超时同一语义的提前触发，都不替用户选答案。审计记 TIMEOUT + 空答案（用户确实做了「跳过」动作）。
     */
    boolean resolveAskIgnore(String askId, String uid) {
        ToolApproval rec = loadPendingAsk(askId, uid, "忽略人");
        if (rec == null){ return false; }
        List<HitlDecisionService.QItem> qs = parseQuestions(rec.getRequestArgs());
        if (qs.isEmpty()){ return false; }
        HitlPendingRegistry.PendingAsk p = registry.pendingAsks.get(askId);
        if (p == null) {
            markAskResolved(askId, "TIMEOUT", null, uid);
            log.info("[ASK] 唤醒句柄已不在，忽略动作无处生效: askId={} session={}", askId, rec.getSessionId());
            return false;
        }
        if (uid == null || !uid.equals(p.userId())){ return false; }
        String combined = buildCombinedAnswer(askId, uid, qs, null, "IGNORE");
        return p.future().complete(combined);
    }

    /** 按 ID 取待答记录并校验归属与 PENDING 状态；不满足返回 null（与调用方原逐条校验等价） */
    private ToolApproval loadPendingAsk(String askId, String uid, String who) {
        if (askId == null || askId.isBlank()){ return null; }
        ToolApproval rec = toolApprovalMapper.selectById(askId);
        if (rec == null || !"askUser".equals(rec.getToolName())){ return null; }
        if (uid == null || !uid.equals(rec.getUserId())) {
            log.warn("[ASK] {}非本轮用户，拒绝: askId={} by={}", who, askId, uid);
            return null;
        }
        if (!"PENDING".equals(rec.getStatus())){ return null; }
        return rec;
    }

    /**
     * 待答提问列表（卡片持久化后的恢复入口）：按会话取本人名下仍是 PENDING 的 askUser 记录，
     * 供前端在会话加载/切换、或点开 tool.ask 通知进入会话时重建提问卡。
     * <p>{@code live=false} 表示卡片还在但唤醒句柄已不在（进程重启；多副本下也可能是那轮挂在别的实例），
     * 此时作答送不到模型，前端按「本轮已结束」提示而不是给一个静默失败的输入框。
     * 倒计时以 DB 的 {@code createdAt} + 当前窗口换算，与后端阻塞超时同源。
     */
    List<HitlAskCardVo> listPendingAsks(String sessionId, String uid) {
        if (uid == null || uid.isBlank()){ return new ArrayList<>(); }
        return queryPendingAsks(sessionId, uid);
    }

    /**
     * 按会话列待答提问卡，<b>不比对 user_id</b>。
     * <p>免登录分享链路的提问卡行记的是<b>发布者</b> uid（游客轮按发布者身份装载检索与默认模型，
     * 见 {@code ShareController.chat} 的 {@code .userId(owner.getUid())}），所以游客侧没法按 uid 认归属——
     * 那会把 `share-visitor:{id}` 一律挡在门外，卡片刷新后就再也取不回来。
     * <p>调用方<b>必须</b>先自行确认「这个会话属于这个访客」（{@code sessionService.assertOwned}），
     * 与游客侧 stop / feedback / chat-run 三个端点同一套两跳判据。
     */
    List<HitlAskCardVo> listPendingAsksForSession(String sessionId) {
        return queryPendingAsks(sessionId, null);
    }

    /** uid 传 null = 只按会话查（游客侧用），非 null = 叠加归属比对（登录侧用） */
    private List<HitlAskCardVo> queryPendingAsks(String sessionId, String uid) {
        List<HitlAskCardVo> out = new ArrayList<>();
        if (sessionId == null || sessionId.isBlank()){ return out; }
        long window = timeouts.askTimeoutMs();
        try {
            LambdaQueryWrapper<ToolApproval> q = new LambdaQueryWrapper<ToolApproval>()
                    .eq(ToolApproval::getSessionId, sessionId)
                    .eq(ToolApproval::getToolName, "askUser")
                    // CONTINUED = 前台等待已结束但问题仍可答（DSH 的同名状态）：一样要能取回来作答
                    .in(ToolApproval::getStatus, "PENDING", "CONTINUED")
                    .orderByAsc(ToolApproval::getCreatedAt);
            if (uid != null && !uid.isBlank()) {
                q.eq(ToolApproval::getUserId, uid);
            }
            List<ToolApproval> rows = toolApprovalMapper.selectList(q);
            for (ToolApproval rec : rows) {
                HitlAskCardVo card = pendingAskCard(rec, window);
                if (card != null){ out.add(card); }
                if (out.size() >= 10){ break; }// 一卡最多 6 问、一轮最多 3 卡，10 条封顶纯属防御// 一卡最多 6 问、一轮最多 3 卡，10 条封顶纯属防御
            }
        } catch (Exception e) {
            log.warn("[ASK] 待答提问查询失败 session={}: {}", sessionId, e.getMessage());
        }
        return out;
    }

    private HitlAskCardVo pendingAskCard(ToolApproval rec, long window) {
        List<HitlDecisionService.QItem> qs = parseQuestions(rec.getRequestArgs());
        if (qs.isEmpty()){ return null; }
        boolean continued = "CONTINUED".equals(rec.getStatus());
        long createdMs = createdMs(rec);
        long remaining = continued ? 0L
                : (createdMs > 0 ? Math.max(0L, createdMs + window - System.currentTimeMillis()) : window);
        return new HitlAskCardVo(
                rec.getId(),
                // 归属轮次：恢复出来的卡片要挂回它自己那一轮的气泡（NULL=补列前的存量，前端按原口径处理）
                rec.getTurnId() == null ? "" : rec.getTurnId(),
                questionsPayload(qs),
                window,
                remaining,
                createdMs,
                // 已过期但还没被超时路径收尾（超时分支落终态需要工具线程醒一次）：不再当作可答卡片重建
                !continued && remaining <= 0,
                continued,
                // CONTINUED 卡答了照样有人接：答案作为一条用户消息 steer 进会话，不依赖那次工具调用的句柄
                continued || registry.pendingAsks.containsKey(rec.getId()));
    }

    private static long createdMs(ToolApproval rec) {
        return rec.getCreatedAt() == null ? 0L
                : rec.getCreatedAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /** 更新提问记录为终态（幂等：已非 PENDING 直接返回 false；uid 不匹配拒绝；answer 可空）。best-effort 不抛 */
    boolean markAskResolved(String askId, String status, String answer, String uid) {
        try {
            ToolApproval rec = toolApprovalMapper.selectById(askId);
            if (rec == null){ return false; }
            if (uid != null && !uid.equals(rec.getUserId())) {
                log.warn("[ASK] 答题人非本轮用户（DB），拒绝: askId={} by={}", askId, uid);
                return false;
            }
            if (!"PENDING".equals(rec.getStatus())){ return false; }// 已处理，幂等// 已处理，幂等
            toolApprovalMapper.update(null, new LambdaUpdateWrapper<ToolApproval>()
                    .eq(ToolApproval::getId, askId)
                    .set(ToolApproval::getStatus, status)
                    .set(ToolApproval::getAnswer, answer)
                    .set(ToolApproval::getResolvedAt, LocalDateTime.now()));
            return true;
        } catch (Exception e) {
            log.warn("[ASK] 提问裁决落库失败: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 提问卡前台等待到点：落 {@code CONTINUED}——<b>不是终态</b>，卡片仍可答。
     * <p>与 {@code TIMEOUT} 的区别就是 DSH 那条「超时是 pending，不是跳过」：模型收到的是
     * 「问题仍可答」的说明，用户回来作答时答案作为一条新的用户消息送进会话，而不是回灌那次工具调用。
     * {@code resolvedAt} 留空：这张卡还没被裁决。
     */
    boolean markAskContinued(String askId, String notice) {
        try {
            ToolApproval rec = askId == null ? null : toolApprovalMapper.selectById(askId);
            if (rec == null || !"askUser".equals(rec.getToolName()) || !"PENDING".equals(rec.getStatus())) {
                return false;
            }
            toolApprovalMapper.update(null, new LambdaUpdateWrapper<ToolApproval>()
                    .eq(ToolApproval::getId, askId)
                    .eq(ToolApproval::getStatus, "PENDING")
                    .set(ToolApproval::getStatus, "CONTINUED")
                    .set(ToolApproval::getAnswer, notice));
            return true;
        } catch (Exception e) {
            log.warn("[ASK] 提问转 pending 落库失败: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 迟到作答：把 {@code CONTINUED} 那张卡收尾。答案只入审计——模型侧由客户端把整批答案
     * 作为一条用户消息 steer 进会话（DSH 的 {@code answer_to_pending_question}）。
     * <p>没有「忽略」这一档：DSH 里跳过就是<b>空答案的那一题</b>，仍是一批作答，不是另一个人工动作。
     *
     * @return true = 这一行确实被本次收尾；false = 不存在/非本人/不是 CONTINUED（重复提交天然幂等）
     */
    boolean closeContinuedAsk(String askId, String uid, List<String> answers) {
        try {
            ToolApproval rec = askId == null ? null : toolApprovalMapper.selectById(askId);
            if (rec == null || !"askUser".equals(rec.getToolName()) || !"CONTINUED".equals(rec.getStatus())) {
                return false;
            }
            if (uid == null || !uid.equals(rec.getUserId())) {
                log.warn("[ASK] 迟到作答人非本轮用户，拒绝: askId={} by={}", askId, uid);
                return false;
            }
            toolApprovalMapper.update(null, new LambdaUpdateWrapper<ToolApproval>()
                    .eq(ToolApproval::getId, askId)
                    .eq(ToolApproval::getStatus, "CONTINUED")
                    .set(ToolApproval::getStatus, "ANSWERED")
                    .set(ToolApproval::getAnswer, JSON.toJSONString(answers == null ? List.of() : answers))
                    .set(ToolApproval::getResolvedAt, LocalDateTime.now()));
            return true;
        } catch (Exception e) {
            log.warn("[ASK] 迟到作答收尾失败: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 组装批量答案：未作答的问题<b>不替用户选</b>——把「这一题没答」如实回给模型，让它基于已有
     * 信息自行推进或在正文里请用户回复。此前按推荐项（options[0]）代答：即便附了「并非用户亲自选择」
     * 的注脚，模型转述时仍会把默认决策讲成用户亲选，且业界（Claude Code 到期取消、Cursor 上报 skip）
     * 都没有「超时即替人选第一项」这一档。
     * 落库 answer 列（TEXT），返回工具结果文本（单问退化为纯文本，多问为 JSON 数组字符串，与问题下标对齐）。
     */
    String buildCombinedAnswer(String askId, String uid, List<HitlDecisionService.QItem> qs,
                               List<String> userAnswers, String mode) {
        List<String> finalAnswers = new ArrayList<>();
        for (int i = 0; i < qs.size(); i++) {
            String ua = (userAnswers != null && i < userAnswers.size()) ? userAnswers.get(i) : null;
            if (ua != null && !ua.trim().isEmpty()) {
                finalAnswers.add(ua.trim());
                continue;
            }
            // 统一前缀「（用户未回答这一题」：前端问答记录据此渲染成「未作答」，
            // 不把给模型看的处置指令原样摊给用户（见 web/src/chat/projections.js askUserView）
            String lead = switch (mode) {
                case "IGNORE" -> "（用户未回答这一题（点了忽略）";
                case "TIMEOUT" -> "（用户未回答这一题（已超时）";
                default -> "（用户未回答这一题（提交时留空）";
            };
            finalAnswers.add(lead + "。请基于已有信息自行判断，不要替用户假定选择，也不要重复提问。）");
        }
        String answerJson = JSON.toJSONString(finalAnswers);
        String status = "APPROVED".equals(mode) ? "APPROVED" : "TIMEOUT";
        markAskResolved(askId, status, answerJson, uid);
        if (qs.size() == 1){ return finalAnswers.get(0); }
        return answerJson;
    }

    /** 从落库 request_args 还原问题列表（{questions:[{topic?,question,options}]}）。
     *  {@code multi} 走 {@code getBooleanValue}：缺字段与显式 false 都是单选。 */
    List<HitlDecisionService.QItem> parseQuestions(String argsJson) {
        List<HitlDecisionService.QItem> out = new ArrayList<>();
        try {
            JSONObject args = JSON.parseObject(argsJson);
            if (args == null){ return out; }
            JSONArray arr = args.getJSONArray("questions");
            if (arr == null){ return out; }
            for (int i = 0; i < arr.size(); i++) {
                JSONObject o = arr.getJSONObject(i);
                if (o == null){ continue; }
                String q = o.getString("question");
                if (q == null || q.isEmpty()){ continue; }
                JSONArray opts = o.getJSONArray("options");
                List<String> os = opts == null ? List.of() : opts.toJavaList(String.class);
                out.add(new HitlDecisionService.QItem(o.getString("topic") == null ? "" : o.getString("topic"),
                        q, os, o.getBooleanValue("multi")));
            }
        } catch (Exception e) {
            log.warn("[ASK] 解析提问参数失败: {}", e.getMessage());
        }
        return out;
    }

    /** questions → request_args JSON（TEXT 列，放宽到 8000 字符防多问题截断） */
    String askArgsJson(List<HitlDecisionService.QItem> qs) {
        String json = JSON.toJSONString(Map.of("questions", qs.stream().map(this::askQuestionToMap).toList()));
        return json.length() > ASK_ARGS_MAX ? json.substring(0, ASK_ARGS_MAX) : json;
    }

    /** questions → SSE/待答列表用的 Map 数组（与落库同源） */
    List<HitlAskQuestionVo> questionsPayload(List<HitlDecisionService.QItem> qs) {
        return qs.stream()
                .map(x -> new HitlAskQuestionVo(x.topic().isEmpty() ? null : x.topic(),
                        x.question(), x.options(), x.multi() ? Boolean.TRUE : null))
                .toList();
    }

    /** 单题 → Map（topic 可空省略；multi 只在为真时写，与引擎 {@code askCard} 那份同形） */
    private Map<String, Object> askQuestionToMap(HitlDecisionService.QItem x) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (!x.topic().isEmpty()){ m.put("topic", x.topic()); }
        m.put("question", x.question());
        m.put("options", x.options());
        if (x.multi()){ m.put("multi", true); }
        return m;
    }

    /** 会话终止：把该会话挂着的提问卡落终态（不写答案），返回写入条数 */
    int markAsksTerminal(String sessionId, String endReason) {
        int written = 0;
        for (var e : registry.pendingAsks.entrySet()) {
            if (!sessionId.equals(e.getValue().sessionId())){ continue; }
            if (markAskResolved(e.getKey(), endReason, null, e.getValue().userId())){ written++; }
        }
        return written;
    }

    /** 会话终止：解开该会话挂着的提问等待（按中止） */
    void releaseAsks(String sessionId, String endReason) {
        String abortHint = "STOPPED".equals(endReason) ? "用户已停止本轮" : "本轮长时间无人查看，已中止";
        registry.pendingAsks.values().stream()
                .filter(p -> sessionId.equals(p.sessionId()))
                // 刻意不用 CancellationException：CompletableFuture.get() 对它有特殊分支——原样直抛、
                // 不包成 ExecutionException，会绕过提问等待处既有的「用户中止本轮」兜底，冒成系统异常
                .forEach(p -> p.future().completeExceptionally(new IllegalStateException(abortHint)));
    }
}
