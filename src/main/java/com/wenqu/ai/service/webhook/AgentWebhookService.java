package com.wenqu.ai.service.webhook;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.service.chat.TurnSource;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.mapper.WebhookDeliveryMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.WebhookDelivery;
import com.wenqu.ai.service.agents.AgentShareService;
import com.wenqu.ai.service.config.ConfigCryptoService;
import com.wenqu.ai.service.org.NotificationService;
import com.wenqu.ai.util.OutboundWebhook;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 智能体轮终 webhook 出站（对外能力第二批）：智能体配置了 {@code callback_url} 时，
 * 每轮结束把签名结果 POST 给宿主系统——「跑完了主动送出去」，支撑无人值守嵌入。
 * <p>
 * <b>与工作流第 1 期的终态回调是两条线</b>：那边是运行级 fire-and-forget（失败仅告警），
 * 这边是<b>至少一次</b>——每次出站先落 {@code c_ai_webhook_delivery} 再发，失败按固定 60s
 * 间隔重试共 4 次（参数已退役，固化为代码常量），耗尽置 exhausted 并给智能体主人发站内通知。
 * 接收方按 payload 里的 turnId/messageId 幂等去重。
 * <p>
 * <b>挂点与过滤</b>：引擎 finish 的 done 发射之后 + failLoud（开局即败的最小载荷）两处调用。
 * 过滤与 {@code TurnNotifyService} 同一口径但独立实现（取数面不同，不能借它的签名）：
 * 只发用户发起的顶层轮（{@code TurnSource.USER}；定时/工作流子轮/咨询子轮/免登录访客/字面量兜底身份一律不发），
 * 游客轮另有显式闸。
 * <p>
 * <b>异步纪律</b>（对齐 TurnNotifyService）：一切异常只记 WARN 不上抛，投递与重试都不许
 * 反过来影响问答收口；异步线程无登录态，归属一律按会话行回查，不读 RequestUser。
 * <p>
 * 线程池拒投有显式出路（雷区清单第 6 条）：{@code ThreadPoolManager.execute} 返回 false
 * 时投递行保持 pending、next_retry_at=now，扫描任务下一拍补发——不丢数据。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentWebhookService {

    public static final String EVENT_TURN_FINISHED = "agent.turn.finished";

    /** v1 run 终态（A 期第二批）：与轮终回调二选一，幂等键是 runId 而不是 turnId/messageId */
    public static final String EVENT_RUN_FINISHED = "run.finished";

    /** 首发失败后的重试次数上限（含首发共 5 次投递），用尽即 exhausted */
    static final int RETRY_MAX = 4;
    /** 相邻两次投递的固定间隔（毫秒）：2026-12-11 参数退役，间隔不再走设置项 */
    static final long RETRY_INTERVAL_MS = 60_000L;
    /** 给模型的正文进 payload 的截断（64KB——完整正文落库在 c_ai_message，宿主要长文自己拉） */
    private static final int CONTENT_MAX_CHARS = 64_000;

    private final AgentMapper agentMapper;
    private final WebhookDeliveryMapper deliveryMapper;
    private final ConfigCryptoService cryptoService;
    private final NotificationService notifications;

    // ==================== 轮终一拍（引擎 finish / failLoud 调用） ====================

    /**
     * 一轮结束的出站入口。参数是<b>调用线程上的快照</b>：异步侧只拿标量与已拷贝的集合，
     * 不读任何活对象（cmd 按字段展开，payload 在异步侧新构造）。
     *
     * @param status  completed / stopped / failed（stopped=用户主动停，宿主同样该知道）
     * @param failure 失败原因（给宿主排障的原文；completed/stopped 为空）
     */
    /** 轮终出站事件包：onTurnFinished 入口与投递/补发/载荷全链共用。 */
    record TurnEvent(String uid, String agentId, String apiKeyId, String sessionId, String turnId,
                     String status, String failure, String content, String messageId,
                     java.util.Map<String, Object> tokens, java.util.List<java.util.Map<String, Object>> artifacts,
                     long elapsedMs) {
    }

    /** run 终态出站事件包：onRunFinished 入口与投递/载荷共用。 */
    public record RunEvent(String runId, String uid, String agentId, String apiKeyId, String sessionId,
                           String status, String errorCode, String errorMessage, String content,
                           long elapsedMs) {
    }

    /** 轮终出站入口参数包：命令 + 轮次/状态/失败原因 + 正文/消息/用量/产物/耗时。 */
    public record TurnFinishReq(ChatCommand cmd, String turnId, String status, String failure,
                                String finalContent, String messageId, Map<String, Object> tokens,
                                List<Map<String, Object>> artifacts, long elapsedMs) {
    }

    public void onTurnFinished(TurnFinishReq req) {
        try {
            if (!isDeliverable(req.cmd())){ return; }
            TurnEvent ev = toTurnEvent(req);
            dispatchTurnEvent(ev);
        } catch (Exception e) {
            log.warn("[WEBHOOK] 轮终出站入口异常（旁路）: {}", e.getMessage());
        }
    }

    /** 是否该发轮终 webhook：只发用户发起的顶层轮（定时/工作流子轮/访客/字面量兜底身份一律不发）。 */
    private static boolean isDeliverable(ChatCommand cmd) {
        if (cmd == null){ return false; }
        // A 期 run 原语：v1 轮由 OpenRunEmitter.finish 单点发 run.finished（payload 带 runId）。
        // 这里必须跳过，否则同一轮会同时收到 agent.turn.finished 与 run.finished 两种终态。
        if ("open-run".equals(cmd.getSourceName())){ return false; }
        if (!isTopLevelUserTurn(cmd)){ return false; }
        if (!isDeliverableUid(cmd.getUserId())){ return false; }
        return cmd.getAgentId() != null && !cmd.getAgentId().isBlank();
    }

    private static boolean isTopLevelUserTurn(ChatCommand cmd) {
        // 发起方过滤与 TurnNotifyService.turnUid 同口径：null/空=老调用方没登记（按用户轮放行），
        // 只有显式的非 user 来源（定时/工作流子轮/咨询子轮）不发
        String src = cmd.getSource();
        if (src != null && !src.isBlank() && !TurnSource.USER.equals(src)){ return false; }
        if (cmd.getParentSessionId() != null && !cmd.getParentSessionId().isBlank()){ return false; }
        return !cmd.isGuestMode();   // 免登录分享轮不发（与工具游客口径一致）
    }

    private static boolean isDeliverableUid(String uid) {
        if (uid == null || uid.isBlank() || RequestUser.SYSTEM.equals(uid) || "guest".equals(uid)){ return false; }
        return !uid.startsWith(AgentShareService.VISITOR_UID_PREFIX);
    }

    private static TurnEvent toTurnEvent(TurnFinishReq req) {
        return new TurnEvent(req.cmd().getUserId(), req.cmd().getAgentId(), req.cmd().getApiKeyId(),
                req.cmd().getSessionId(), req.turnId(), req.status(), req.failure(),
                req.finalContent() == null ? "" : req.finalContent(), req.messageId(),
                req.tokens() == null ? Map.of() : req.tokens(),
                req.artifacts() == null ? List.of() : req.artifacts(), req.elapsedMs());
    }

    private void dispatchTurnEvent(TurnEvent ev) {
        boolean submitted = com.wenqu.ai.thread.ThreadPoolManager.execute(() -> deliverQuietly(ev));
        if (!submitted) {
            // 拒投：显式出路——把这一轮记成到期 pending，扫描任务下一拍补发（不丢）
            log.warn("[WEBHOOK] 线程池拒投，转扫描补发: session={}", ev.sessionId());
            scheduleImmediateRetry(ev);
        }
    }

    private void deliverQuietly(TurnEvent ev) {
        try {
            deliver(ev);
        } catch (Exception e) {
            log.warn("[WEBHOOK] 轮终投递失败（旁路，不影响问答）: session={} : {}",
                    ev.sessionId(), e.getMessage());
        }
    }

    // ==================== v1 run 终态（A 期第二批） ====================

    /**
     * v1 run 终态出站。挂点是 {@code OpenRunEmitter.finish} → {@code OpenRunService.finish}，
     * 整轮只有这一个收敛点（done/error 都过它），所以天然单发；engine 侧的轮终回调已按
     * {@code sourceName="open-run"} 跳过，不会双发。
     *
     * <p>投递、退避重试、扫描补发、HMAC 签名全部复用本类既有机制，只是事件名与幂等键换成
     * runId。幂等有两层：应用层先查（省一次无谓 insert），DB 唯一键
     * {@code uk_wh_run_id} 兜并发——同一 run 重投绝不产生第二条业务记录。</p>
     */
    public void onRunFinished(RunEvent event) {
        String runId = event.runId();
        if (runId == null || runId.isBlank()){ return; }
        // 与旧入口同口径：content 永不 null（下游 buildRunPayload 会对它调 length()）
        RunEvent ev = event.content() != null ? event : new RunEvent(event.runId(), event.uid(),
                event.agentId(), event.apiKeyId(), event.sessionId(), event.status(), event.errorCode(),
                event.errorMessage(), "", event.elapsedMs());
        try {
            if (!deliveryMapper.selectList(new LambdaQueryWrapper<WebhookDelivery>()
                    .eq(WebhookDelivery::getRunId, runId).last("LIMIT 1")).isEmpty()) { return; }
            boolean submitted = com.wenqu.ai.thread.ThreadPoolManager.execute(() -> {
                try {
                    deliverRun(ev, true);
                } catch (Exception e) {
                    log.warn("[WEBHOOK] run.finished 投递失败（旁路）: run={} : {}", runId, e.getMessage());
                }
            });
            if (!submitted) {
                // 拒投不丢：只落到期 pending 行，扫描任务下一拍补发（与轮终回调同纪律）
                log.warn("[WEBHOOK] 线程池拒投，run.finished 转扫描补发: run={}", runId);
                deliverRun(ev, false);
            }
        } catch (Exception e) {
            log.warn("[WEBHOOK] run.finished 出站入口异常（旁路）: {}", e.getMessage());
        }
    }

    /** 落行 + 首发；{@code immediate=false} 只落到期 pending 行，交给 sweepRetry */
    private void deliverRun(RunEvent ev, boolean immediate) {
        String runId = ev.runId();
        String uid = ev.uid();
        String agentId = ev.agentId();
        String sessionId = ev.sessionId();
        String status = ev.status();
        String errorCode = ev.errorCode();
        String errorMessage = ev.errorMessage();
        String content = ev.content();
        long elapsedMs = ev.elapsedMs();
        Agent agent = agentId == null || agentId.isBlank() ? null : agentMapper.selectById(agentId);
        if (agent == null || agent.getCallbackUrl() == null || agent.getCallbackUrl().isBlank()){ return; }
        // 并发兜底：两层查之间可能已经有别的线程落了行，唯一键会挡下来
        if (!deliveryMapper.selectList(new LambdaQueryWrapper<WebhookDelivery>()
                .eq(WebhookDelivery::getRunId, runId).last("LIMIT 1")).isEmpty()) { return; }
        String secret = decryptSecret(agent.getCallbackSecret());
        WebhookDelivery row = new WebhookDelivery();
        row.setId(UUID.randomUUID().toString());
        row.setUid(uid);
        row.setAgentId(agentId);
        row.setRunId(runId);
        row.setSessionId(sessionId);
        row.setEvent(EVENT_RUN_FINISHED);
        row.setUrl(agent.getCallbackUrl().trim());
        row.setPayload(JSON.toJSONString(buildRunPayload(ev, agent)));
        row.setStatus(WebhookDelivery.STATUS_PENDING);
        row.setAttempts(0);
        row.setNextRetryAt(immediate ? null : LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        try {
            deliveryMapper.insert(row);
        } catch (org.springframework.dao.DuplicateKeyException dup) {
            log.debug("[WEBHOOK] run.finished 幂等命中，跳过重复投递: run={}", runId);
            return;
        }
        if (immediate){ attempt(row, secret); }
    }

    /** run.finished 出站载荷：幂等键 runId；与 GET /runs/{id} 同口径，不含堆栈 */
    private Map<String, Object> buildRunPayload(RunEvent ev, Agent agent) {
        String runId = ev.runId();
        String sessionId = ev.sessionId();
        String apiKeyId = ev.apiKeyId();
        String status = ev.status();
        String errorCode = ev.errorCode();
        String errorMessage = ev.errorMessage();
        String content = ev.content();
        long elapsedMs = ev.elapsedMs();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("event", EVENT_RUN_FINISHED);
        p.put("runId", runId);
        p.put("sessionId", sessionId);
        p.put("agentId", agent.getId());
        p.put("agentName", agent.getName() == null ? "" : agent.getName());
        if (apiKeyId != null && !apiKeyId.isBlank()){ p.put("apiKeyId", apiKeyId); }
        p.put("status", status);
        if (errorCode != null && !errorCode.isBlank()){ p.put("errorCode", errorCode); }
        if (errorMessage != null && !errorMessage.isBlank()){ p.put("errorMessage", clip(errorMessage, 500)); }
        p.put("finalContent", content.length() > CONTENT_MAX_CHARS
                ? content.substring(0, CONTENT_MAX_CHARS) + "\n…（超长截断，完整正文请按 runId 回查）"
                : content);
        p.put("elapsedMs", elapsedMs);
        p.put("contract", "/api/ai/v1/openapi.json");
        return p;
    }

    // ==================== 投递与重试 ====================

    /** 落行 + 首发（异步线程内执行） */
    private void deliver(TurnEvent ev) {
        String uid = ev.uid();
        String agentId = ev.agentId();
        String apiKeyId = ev.apiKeyId();
        String sessionId = ev.sessionId();
        String turnId = ev.turnId();
        String status = ev.status();
        String failure = ev.failure();
        String content = ev.content();
        String messageId = ev.messageId();
        Map<String, Object> tokens = ev.tokens();
        List<Map<String, Object>> artifacts = ev.artifacts();
        long elapsedMs = ev.elapsedMs();
        Agent agent = agentMapper.selectById(agentId);
        if (agent == null || agent.getCallbackUrl() == null || agent.getCallbackUrl().isBlank()){ return; }
        String url = agent.getCallbackUrl().trim();
        String secret = decryptSecret(agent.getCallbackSecret());
        String payload = JSON.toJSONString(buildPayload(ev, agent.getName()));
        WebhookDelivery row = new WebhookDelivery();
        row.setId(UUID.randomUUID().toString());
        row.setUid(uid);
        row.setAgentId(agentId);
        row.setTurnId(turnId);
        row.setSessionId(sessionId);
        row.setEvent(EVENT_TURN_FINISHED);
        row.setUrl(url);
        row.setPayload(payload);
        row.setStatus(WebhookDelivery.STATUS_PENDING);
        row.setAttempts(0);
        row.setCreateTime(LocalDateTime.now());
        try {
            deliveryMapper.insert(row);
        } catch (org.springframework.dao.DuplicateKeyException dup) {
            log.debug("[WEBHOOK] turn.finished 幂等命中，跳过重复投递: turn={}", turnId);
            return;
        }
        attempt(row, secret);
    }

    /** 单次尝试并按结果收口（成功置 success；失败排下一次重试或置 exhausted+通知） */
    private void attempt(WebhookDelivery row, String secret) {
        Map<String, String> headers = row.getRunId() == null || row.getRunId().isBlank()
                ? Map.of("X-Wenqu-Turn-Id", row.getTurnId() == null ? "" : row.getTurnId())
                : Map.of("X-Wenqu-Run-Id", row.getRunId());
        OutboundWebhook.Receipt r = OutboundWebhook.post(row.getUrl(), row.getEvent(),
                headers, secret, row.getPayload());
        String bizId = row.getRunId() == null || row.getRunId().isBlank()
                ? "turn=" + row.getTurnId() : "run=" + row.getRunId();
        int attempts = nz(row.getAttempts()) + 1;
        LambdaUpdateWrapper<WebhookDelivery> uw = new LambdaUpdateWrapper<WebhookDelivery>()
                .eq(WebhookDelivery::getId, row.getId())
                .set(WebhookDelivery::getAttempts, attempts)
                .set(WebhookDelivery::getLastStatus, r.status())
                .set(WebhookDelivery::getLastError, r.error() == null
                        ? (r.ok() ? null : "HTTP " + r.status())
                        : clip(r.error(), 490));
        if (r.ok()) {
            uw.set(WebhookDelivery::getStatus, WebhookDelivery.STATUS_SUCCESS)
                    .set(WebhookDelivery::getFinishTime, LocalDateTime.now());
            log.info("[WEBHOOK] 送达: {} url={} 第 {} 次", bizId, row.getUrl(), attempts);
        } else if (attempts > RETRY_MAX) {
            uw.set(WebhookDelivery::getStatus, WebhookDelivery.STATUS_EXHAUSTED)
                    .set(WebhookDelivery::getFinishTime, LocalDateTime.now());
            notifyExhausted(row, attempts, r);
            log.warn("[WEBHOOK] 重试耗尽: {} url={} 共 {} 次", bizId, row.getUrl(), attempts);
        } else {
            uw.set(WebhookDelivery::getStatus, WebhookDelivery.STATUS_PENDING)
                    .set(WebhookDelivery::getNextRetryAt, LocalDateTime.now().plusNanos(RETRY_INTERVAL_MS * 1_000_000));
            log.warn("[WEBHOOK] 投递失败，{}s 后重试（第 {}/{} 次）: turn={} : {}",
                    RETRY_INTERVAL_MS / 1000, attempts, RETRY_MAX + 1, bizId,
                    r.error() != null ? r.error() : "HTTP " + r.status());
        }
        deliveryMapper.update(null, uw);
    }

    /** 扫描补发（ScheduleCenter 调）：到期 pending 行逐条重试；返回本轮处理量（空跑免记日志） */
    public int sweepRetry() {
        List<WebhookDelivery> due = deliveryMapper.selectList(new LambdaQueryWrapper<WebhookDelivery>()
                .eq(WebhookDelivery::getStatus, WebhookDelivery.STATUS_PENDING)
                .and(w -> w.isNull(WebhookDelivery::getNextRetryAt)
                        .or().le(WebhookDelivery::getNextRetryAt, LocalDateTime.now()))
                .last("LIMIT 20"));
        int n = 0;
        for (WebhookDelivery row : due) {
            try {
                Agent agent = row.getAgentId() == null ? null : agentMapper.selectById(row.getAgentId());
                // 智能体已删或回调已清：投递行就地 exhausted（配置都没了，重试没有意义）
                if (agent == null || agent.getCallbackUrl() == null || agent.getCallbackUrl().isBlank()) {
                    deliveryMapper.update(null, new LambdaUpdateWrapper<WebhookDelivery>()
                            .eq(WebhookDelivery::getId, row.getId())
                            .set(WebhookDelivery::getStatus, WebhookDelivery.STATUS_EXHAUSTED)
                            .set(WebhookDelivery::getLastError, "智能体已删除或回调已清空")
                            .set(WebhookDelivery::getFinishTime, LocalDateTime.now()));
                    continue;
                }
                attempt(row, decryptSecret(agent.getCallbackSecret()));
                n++;
            } catch (Exception e) {
                log.warn("[WEBHOOK] 重试单笔失败（不影响其余）: id={} : {}", row.getId(), e.getMessage());
            }
        }
        return n;
    }

    // ==================== 内部 ====================

    /** 线程池拒投的显式出路：直接落一条到期 pending 行（首发都没发出去，attempts=0） */
    private void scheduleImmediateRetry(TurnEvent ev) {
        String sessionId = ev.sessionId();
        try {
            String uid = ev.uid();
            String agentId = ev.agentId();
            String turnId = ev.turnId();
            Agent agent = agentMapper.selectById(agentId);
            if (agent == null || agent.getCallbackUrl() == null || agent.getCallbackUrl().isBlank()){ return; }
            String secret = decryptSecret(agent.getCallbackSecret());
            String payload = JSON.toJSONString(buildPayload(ev, agent.getName()));
            WebhookDelivery row = new WebhookDelivery();
            row.setId(UUID.randomUUID().toString());
            row.setUid(uid);
            row.setAgentId(agentId);
            row.setTurnId(turnId);
            row.setSessionId(sessionId);
            row.setEvent(EVENT_TURN_FINISHED);
            row.setUrl(agent.getCallbackUrl().trim());
            row.setPayload(payload);
            row.setStatus(WebhookDelivery.STATUS_PENDING);
            row.setAttempts(0);
            row.setNextRetryAt(LocalDateTime.now());
            row.setCreateTime(LocalDateTime.now());
            try {
                deliveryMapper.insert(row);
            } catch (org.springframework.dao.DuplicateKeyException dup) {
                log.debug("[WEBHOOK] 拒投兜底幂等命中，跳过重复投递: turn={}", turnId);
            }
        } catch (Exception e) {
            log.warn("[WEBHOOK] 拒投兜底落行失败（尽力而为）: session={} : {}", sessionId, e.getMessage());
        }
    }

    /** 出站载荷（接收方契约：幂等键 turnId/messageId；apiKeyId=调用来源 Key（网页轮不带）；正文 ≤64KB） */
    private Map<String, Object> buildPayload(TurnEvent ev, String agentName) {
        String turnId = ev.turnId();
        String sessionId = ev.sessionId();
        String agentId = ev.agentId();
        String apiKeyId = ev.apiKeyId();
        String status = ev.status();
        String failure = ev.failure();
        String content = ev.content();
        String messageId = ev.messageId();
        Map<String, Object> tokens = ev.tokens();
        List<Map<String, Object>> artifacts = ev.artifacts();
        long elapsedMs = ev.elapsedMs();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", EVENT_TURN_FINISHED);
        payload.put("turnId", turnId);
        payload.put("sessionId", sessionId);
        payload.put("messageId", messageId);
        payload.put("agentId", agentId);
        payload.put("agentName", agentName == null ? "" : agentName);
        // 接入方分流：同一回调地址被多个外部系统共用时，按 Key 归属区分（网页端轮无 Key，省略）
        if (apiKeyId != null && !apiKeyId.isBlank()){ payload.put("apiKeyId", apiKeyId); }
        payload.put("status", status);
        if (failure != null && !failure.isBlank()){ payload.put("failure", failure); }
        payload.put("finalContent", content.length() > CONTENT_MAX_CHARS
                ? content.substring(0, CONTENT_MAX_CHARS) + "\n…（超长截断，完整正文请按 messageId 回查）"
                : content);
        payload.put("artifacts", artifacts);
        payload.put("tokens", tokens);
        payload.put("elapsedMs", elapsedMs);
        return payload;
    }

    private void notifyExhausted(WebhookDelivery row, int attempts, OutboundWebhook.Receipt r) {
        try {
            String why = r.error() != null ? clip(r.error(), 120) : "HTTP " + r.status();
            notifications.create(new NotificationService.NotifyCmd(row.getUid(),
                    Notification.TYPE_AGENT_WEBHOOK_FAILED,
                    "轮终回调一直送不出去",
                    "智能体回调 " + clip(row.getUrl(), 80) + " 重试 " + attempts + " 次仍失败（"
                            + why + "）；本轮结果未送达，请检查接收方服务",
                    "agent", row.getAgentId(),
                    "webhook:" + row.getId(),
                    row.getRunId() == null || row.getRunId().isBlank() ? row.getTurnId() : row.getRunId()));
        } catch (Exception e) {
            log.warn("[WEBHOOK] 耗尽通知发送失败: {}", e.getMessage());
        }
    }

    /** 签名密钥解密（null/空=不签名；解不开按无签名出站，与 HTTP 工具鉴权同一兜底口径） */
    private String decryptSecret(String stored) {
        if (stored == null || stored.isBlank()){ return null; }
        try {
            String plain = cryptoService.decrypt(stored);
            return plain == null || plain.isBlank() ? null : plain;
        } catch (Exception e) {
            log.warn("[WEBHOOK] 回调密钥解密失败，按无签名出站: {}", e.getMessage());
            return null;
        }
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    private static String clip(String s, int max) {
        if (s == null){ return null; }
        String t = s.strip();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }
}
