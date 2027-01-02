package com.wenqu.ai.controller;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.WebhookSubscription;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.webhook.WebhookAccess;
import com.wenqu.ai.service.webhook.WebhookDeliveryQueryService;
import com.wenqu.ai.service.webhook.WebhookEventPublisher;
import com.wenqu.ai.service.webhook.WebhookSubscriptionService;
import com.wenqu.ai.vo.webhook.WebhookDeliveryDetailVo;
import com.wenqu.ai.vo.webhook.WebhookDeliveryVo;
import com.wenqu.ai.vo.webhook.WebhookEventCatalogVo;
import com.wenqu.ai.vo.webhook.WebhookOverviewVo;
import com.wenqu.ai.vo.webhook.WebhookRotateResultVo;
import com.wenqu.ai.vo.webhook.WebhookSubscriptionVo;
import com.wenqu.ai.vo.webhook.WebhookTestResultVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 外部回调管理接口：订阅 CRUD、发送测试、密钥轮换、暂停恢复、投递记录与重发。
 * <p>全部走登录态 + 智能体管理权校验（{@code agent:read} / {@code agent:write}），密钥只写不读。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/agent/{agentId}")
@RequiredArgsConstructor
@Tag(name = "外部回调", description = "智能体外部回调订阅、投递记录与对接信息")
public class AgentWebhookController {

    private static final int DEFAULT_LIMIT = 50;

    private final WebhookSubscriptionService subscriptions;
    private final WebhookDeliveryQueryService deliveries;
    private final WebhookAccess access;

    @Operation(summary = "回调订阅列表", description = "按智能体列出全部回调订阅；密钥只回 secretSet 徽标")
    @Permission("agent:read")
    @GetMapping("/webhook-subscriptions")
    public ResultJson<List<WebhookSubscriptionVo>> listSubs(@PathVariable("agentId") String agentId) {
        return ResultJson.ok(subscriptions.listVos(agentId));
    }

    @Operation(summary = "回调健康概览", description = "订阅启用/暂停数、近 24 小时送达与成功率、待重试数")
    @Permission("agent:read")
    @GetMapping("/webhook-overview")
    public ResultJson<WebhookOverviewVo> overview(@PathVariable("agentId") String agentId) {
        access.ensureManageable(agentId);
        List<WebhookSubscriptionVo> subs = subscriptions.listVos(agentId);
        LocalDateTime since = LocalDateTime.now().minusDays(1);
        var stats = deliveries.stats(agentId, since);
        long ok = stats.success24h();
        int pending = stats.pending();
        int enabled = (int) subs.stream().filter(WebhookSubscriptionVo::enabled).count();
        int paused = (int) subs.stream()
                .filter(s -> WebhookSubscription.STATUS_PAUSED.equals(s.status())).count();
        return ResultJson.ok(new WebhookOverviewVo(subs.size(), enabled, paused,
                ok, stats.total24h(), pending));
    }

    @Operation(summary = "事件目录", description = "可订阅事件名与来源选项，供配置页与对接指引展示")
    @Permission("agent:read")
    @GetMapping("/webhook-events")
    public ResultJson<WebhookEventCatalogVo> eventCatalog(@PathVariable("agentId") String agentId) {
        access.ensureManageable(agentId);
        return ResultJson.ok(new WebhookEventCatalogVo(
                WebhookEventPublisher.ALL_EVENTS, WebhookEventPublisher.SOURCE_OPTIONS));
    }

    @Operation(summary = "新建回调订阅", description = "body: {name, url, secret?, enabled?, events[], sources?, "
            + "customHeaders?}；保存期校验 URL 与 SSRF")
    @Permission("agent:write")
    @PostMapping("/webhook-subscriptions")
    public ResultJson<WebhookSubscriptionVo> create(@PathVariable("agentId") String agentId,
                                                    @RequestBody WebhookSubscriptionService.SaveCmd body) {
        return ResultJson.ok(subscriptions.toVo(subscriptions.create(agentId, body)));
    }

    @Operation(summary = "编辑回调订阅", description = "密钥留空沿用旧值；其余字段整体覆盖")
    @Permission("agent:write")
    @PutMapping("/webhook-subscriptions/{subId}")
    public ResultJson<WebhookSubscriptionVo> update(@PathVariable("agentId") String agentId,
                                                    @PathVariable("subId") String subId,
                                                    @RequestBody WebhookSubscriptionService.SaveCmd body) {
        return ResultJson.ok(subscriptions.toVo(subscriptions.update(agentId, subId, body)));
    }

    @Operation(summary = "删除回调订阅", description = "历史投递记录保留，待重试行就地置耗尽")
    @Permission("agent:write")
    @DeleteMapping("/webhook-subscriptions/{subId}")
    public ResultJson<String> delete(@PathVariable("agentId") String agentId,
                                     @PathVariable("subId") String subId) {
        subscriptions.delete(agentId, subId);
        return ResultJson.ok("ok");
    }

    @Operation(summary = "发送测试", description = "同步投递一条 webhook.test，返回 HTTP 码、耗时与签名；"
            + "不进退避重试与连续失败计数")
    @Permission("agent:write")
    @PostMapping("/webhook-subscriptions/{subId}/test")
    public ResultJson<WebhookTestResultVo> test(@PathVariable("agentId") String agentId,
                                                @PathVariable("subId") String subId) {
        var r = subscriptions.sendTest(agentId, subId);
        return ResultJson.ok(new WebhookTestResultVo(r.status(), r.error(), r.durationMs(), r.signature()));
    }

    @Operation(summary = "轮换签名密钥", description = "body: {secret}；新明文只此一次返回，旧密钥 24 小时内双签过渡")
    @Permission("agent:write")
    @PostMapping("/webhook-subscriptions/{subId}/rotate-secret")
    public ResultJson<WebhookRotateResultVo> rotate(@PathVariable("agentId") String agentId,
                                                    @PathVariable("subId") String subId,
                                                    @RequestBody java.util.Map<String, Object> body) {
        var r = subscriptions.rotateSecret(agentId, subId, body == null ? null
                : (body.get("secret") == null ? null : String.valueOf(body.get("secret"))));
        return ResultJson.ok(new WebhookRotateResultVo(r.secret(), r.prevExpireAt()));
    }

    @Operation(summary = "暂停回调订阅", description = "body: {reason?}；暂停期间不落新 outbox、不消费 pending")
    @Permission("agent:write")
    @PostMapping("/webhook-subscriptions/{subId}/pause")
    public ResultJson<WebhookSubscriptionVo> pause(@PathVariable("agentId") String agentId,
                                                   @PathVariable("subId") String subId,
                                                   @RequestBody(required = false) java.util.Map<String, Object> body) {
        String reason = body == null || body.get("reason") == null ? null : String.valueOf(body.get("reason"));
        return ResultJson.ok(subscriptions.toVo(subscriptions.pause(agentId, subId, reason)));
    }

    @Operation(summary = "恢复回调订阅", description = "清零连续失败计数并立即补发原有 pending 行")
    @Permission("agent:write")
    @PostMapping("/webhook-subscriptions/{subId}/resume")
    public ResultJson<WebhookSubscriptionVo> resume(@PathVariable("agentId") String agentId,
                                                    @PathVariable("subId") String subId) {
        return ResultJson.ok(subscriptions.toVo(subscriptions.resume(agentId, subId)));
    }

    @Operation(summary = "投递记录列表", description = "按订阅/状态/事件/关键词过滤；limit 默认 50，最大 200")
    @Permission("agent:read")
    @GetMapping("/webhook-deliveries")
    public ResultJson<List<WebhookDeliveryVo>> deliveries(
            @PathVariable("agentId") String agentId, WebhookDeliveryQueryParams params) {
        int limit = params.limit() == null ? DEFAULT_LIMIT : params.limit();
        return ResultJson.ok(deliveries.listVos(agentId,
                new WebhookDeliveryQueryService.Query(params.subId(), params.status(),
                        params.event(), params.keyword(), limit)));
    }

    @Operation(summary = "投递详情", description = "含请求体原文、响应体片段与尝试时间线")
    @Permission("agent:read")
    @GetMapping("/webhook-deliveries/{deliveryId}")
    public ResultJson<WebhookDeliveryDetailVo> deliveryDetail(@PathVariable("agentId") String agentId,
                                                              @PathVariable("deliveryId") String deliveryId) {
        var detail = deliveries.detailVo(agentId, deliveryId);
        return detail == null ? ResultJson.error(404, "投递记录不存在") : ResultJson.ok(detail);
    }

    @Operation(summary = "手动重发", description = "把终态投递行重置为 pending，attempts 归零重计")
    @Permission("agent:write")
    @PostMapping("/webhook-deliveries/{deliveryId}/resend")
    public ResultJson<WebhookDeliveryVo> resend(@PathVariable("agentId") String agentId,
                                                @PathVariable("deliveryId") String deliveryId) {
        return ResultJson.ok(deliveries.toVo(deliveries.resend(agentId, deliveryId)));
    }

    /** 投递查询参数封装（避免控制器方法参数超限） */
    public record WebhookDeliveryQueryParams(String subId, String status, String event,
                                             String keyword, Integer limit) {
    }
}
