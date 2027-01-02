package com.wenqu.ai.service.webhook;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.WebhookSubscriptionMapper;
import com.wenqu.ai.model.WebhookSubscription;
import com.wenqu.ai.vo.webhook.WebhookSubscriptionVo;
import com.wenqu.ai.util.OutboundWebhook;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;

/**
 * 外部回调订阅管理：CRUD / 发送测试 / 密钥轮换 / 暂停恢复 / 旧字段兼容映射。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class WebhookSubscriptionService {

    private static final int MAX_SUBS_PER_AGENT = 10;
    private static final int ROTATE_GRACE_HOURS = 24;
    private static final int TEST_RATE_PER_MIN = 5;
    private static final Map<String, Long> TEST_HITS = new ConcurrentHashMap<>();

    private final WebhookSubscriptionMapper subscriptionMapper;
    private final WebhookAccess access;
    private final WebhookEventPublisher publisher;
    private final WebhookTestSupport testSupport;



    /** 轮换结果：新明文只在这一次响应里可见 */
    public record RotateResult(String secret, LocalDateTime prevExpireAt) {
    }

    /** 发送测试结果 */
    public record TestResult(int status, String error, long durationMs, String signature) {
        public boolean ok() {
            return error == null && status >= 200 && status < 300;
        }
    }

    public List<com.wenqu.ai.vo.webhook.WebhookSubscriptionVo> listVos(String agentId) {
        return list(agentId).stream().map(WebhookSubscriptionVo::from).toList();
    }

    public com.wenqu.ai.vo.webhook.WebhookSubscriptionVo toVo(WebhookSubscription s) {
        return WebhookSubscriptionVo.from(s);
    }

    public List<WebhookSubscription> list(String agentId) {
        manageable(agentId);
        return subscriptionMapper.selectList(new LambdaQueryWrapper<WebhookSubscription>()
                .eq(WebhookSubscription::getAgentId, agentId)
                .orderByAsc(WebhookSubscription::getCreateTime));
    }

    public WebhookSubscription create(String agentId, SaveCmd cmd) {
        manageable(agentId);
        if (subscriptionMapper.selectCount(new LambdaQueryWrapper<WebhookSubscription>()
                .eq(WebhookSubscription::getAgentId, agentId)) >= MAX_SUBS_PER_AGENT) {
            throw new BizException("每个智能体最多配置 " + MAX_SUBS_PER_AGENT + " 个回调");
        }
        WebhookCodec.validate(cmd);
        WebhookSubscription sub = new WebhookSubscription();
        sub.setId("whs_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20));
        sub.setUid(RequestUser.uid());
        sub.setAgentId(agentId);
        sub.setName(cmd.name());
        sub.setUrl(cmd.url().trim());
        if (notBlank(cmd.secret())){ sub.setSecret(WebhookEventPublisher.encrypt(cmd.secret().trim())); }
        sub.setSecretUpdatedAt(cmd.secret() == null || cmd.secret().isBlank() ? null : LocalDateTime.now());
        sub.setEvents(JSON.toJSONString(cmd.events()));
        sub.setFilters(cmd.sources() == null || cmd.sources().isEmpty()
                ? null : WebhookCodec.writeFilters(cmd.sources()));
        sub.setCustomHeaders(WebhookCodec.encryptHeaders(cmd.customHeaders()));
        sub.setEnabled(cmd.enabled() == null ? 1 : (cmd.enabled() ? 1 : 0));
        sub.setStatus(WebhookSubscription.STATUS_ACTIVE);
        sub.setConsecutiveFailures(0);
        sub.setCreateTime(LocalDateTime.now());
        sub.setUpdateTime(LocalDateTime.now());
        subscriptionMapper.insert(sub);
        access.audit().record("[AUDIT] 新建外部回调订阅 operator={} agentId={} subscriptionId={} url={}",
                RequestUser.uid(), agentId, sub.getId(), sub.getUrl());
        return sub;
    }

    public WebhookSubscription update(String agentId, String subId, SaveCmd cmd) {
        manageable(agentId);
        WebhookSubscription sub = mustOwn(agentId, subId);
        WebhookCodec.validate(cmd);
        WebhookSubscription patch = new WebhookSubscription();
        if (notBlank(cmd.name())){ patch.setName(cmd.name().trim()); }
        if (notBlank(cmd.url())){ patch.setUrl(cmd.url().trim()); }
        if (notBlank(cmd.secret())) {
            String prev = sub.getSecret();
            if (notBlank(prev)){
                patch.setSecretPrev(prev);
                patch.setSecretPrevExpire(LocalDateTime.now().plusHours(ROTATE_GRACE_HOURS));
            }
            patch.setSecret(WebhookEventPublisher.encrypt(cmd.secret().trim()));
            patch.setSecretUpdatedAt(LocalDateTime.now());
        }
        patch.setEvents(JSON.toJSONString(cmd.events()));
        patch.setFilters(cmd.sources() == null || cmd.sources().isEmpty()
                ? null : WebhookCodec.writeFilters(cmd.sources()));
        patch.setCustomHeaders(WebhookCodec.encryptHeaders(cmd.customHeaders()));
        if (cmd.enabled() != null){ patch.setEnabled(cmd.enabled() ? 1 : 0); }
        patch.setUpdateTime(LocalDateTime.now());
        subscriptionMapper.update(patch, new LambdaUpdateWrapper<WebhookSubscription>()
                .eq(WebhookSubscription::getId, subId).eq(WebhookSubscription::getAgentId, agentId));
        access.audit().record("[AUDIT] 修改外部回调订阅 operator={} agentId={} subscriptionId={}",
                RequestUser.uid(), agentId, subId);
        return subscriptionMapper.selectById(subId);
    }

    public void delete(String agentId, String subId) {
        manageable(agentId);
        mustOwn(agentId, subId);
        subscriptionMapper.deleteById(subId);
        access.exhaustPending(subId);
        access.audit().record("[AUDIT] 删除外部回调订阅 operator={} agentId={} subscriptionId={}",
                RequestUser.uid(), agentId, subId);
    }

    /** 轮换密钥：旧密钥 24h 内参与双签，新明文只返回这一次 */
    public RotateResult rotateSecret(String agentId, String subId, String secret) {
        manageable(agentId);
        WebhookSubscription sub = mustOwn(agentId, subId);
        if (!notBlank(secret)){ throw new BizException("新签名密钥不能为空"); }
        LocalDateTime expire = LocalDateTime.now().plusHours(ROTATE_GRACE_HOURS);
        subscriptionMapper.update(null, new LambdaUpdateWrapper<WebhookSubscription>()
                .eq(WebhookSubscription::getId, subId)
                .set(WebhookSubscription::getSecretPrev, sub.getSecret())
                .set(WebhookSubscription::getSecretPrevExpire, expire)
                .set(WebhookSubscription::getSecret, WebhookEventPublisher.encrypt(secret.trim()))
                .set(WebhookSubscription::getSecretUpdatedAt, LocalDateTime.now())
                .set(WebhookSubscription::getUpdateTime, LocalDateTime.now()));
        access.audit().record("[AUDIT] 轮换外部回调密钥 operator={} agentId={} subscriptionId={} prevExpire={}",
                RequestUser.uid(), agentId, subId, expire);
        return new RotateResult(secret.trim(), expire);
    }

    public WebhookSubscription pause(String agentId, String subId, String reason) {
        manageable(agentId);
        mustOwn(agentId, subId);
        subscriptionMapper.update(null, new LambdaUpdateWrapper<WebhookSubscription>()
                .eq(WebhookSubscription::getId, subId)
                .set(WebhookSubscription::getStatus, WebhookSubscription.STATUS_PAUSED)
                .set(WebhookSubscription::getPausedReason, notBlank(reason) ? reason.trim() : "手动暂停")
                .set(WebhookSubscription::getUpdateTime, LocalDateTime.now()));
        access.audit().record("[AUDIT] 暂停外部回调订阅 operator={} agentId={} subscriptionId={}",
                RequestUser.uid(), agentId, subId);
        return subscriptionMapper.selectById(subId);
    }

    public WebhookSubscription resume(String agentId, String subId) {
        manageable(agentId);
        mustOwn(agentId, subId);
        subscriptionMapper.update(null, new LambdaUpdateWrapper<WebhookSubscription>()
                .eq(WebhookSubscription::getId, subId)
                .set(WebhookSubscription::getStatus, WebhookSubscription.STATUS_ACTIVE)
                .set(WebhookSubscription::getConsecutiveFailures, 0)
                .set(WebhookSubscription::getPausedReason, null)
                .set(WebhookSubscription::getUpdateTime, LocalDateTime.now()));
        access.duePending(subId);
        access.audit().record("[AUDIT] 恢复外部回调订阅 operator={} agentId={} subscriptionId={}",
                RequestUser.uid(), agentId, subId);
        return subscriptionMapper.selectById(subId);
    }

    /** 发送测试：同步投递一条 webhook.test，不进退避重试与连续失败计数 */
    public TestResult sendTest(String agentId, String subId) {
        manageable(agentId);
        WebhookSubscription sub = mustOwn(agentId, subId);
        String bucket = RequestUser.uid() + ":" + subId;
        long count = TEST_HITS.merge(bucket, 1L, (a, b) -> a + 1L);
        if (count > TEST_RATE_PER_MIN){
            TEST_HITS.put(bucket, 1L);
            throw new BizException("测试发送太频繁，请稍后再试");
        }
        // 过期计数清理（避免键无限增长）
        if (TEST_HITS.size() > 500){ TEST_HITS.clear(); }
        String deliveryId = "whd_test_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String eventId = "evt_test_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("subscriptionId", subId);
        data.put("agentId", agentId);
        data.put("message", "这是一条发送测试通知，说明回调地址与签名已接通");
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("id", eventId);
        env.put("event", WebhookEventPublisher.EVENT_TEST);
        env.put("version", "2");
        env.put("createdAt", LocalDateTime.now().toString());
        env.put("subscriptionId", subId);
        env.put("deliveryId", deliveryId);
        env.put("attempt", 1);
        env.put("data", data);
        String payload = JSON.toJSONString(env);
        String secret = publisher.decryptSecret(sub.getSecret());
                String prev = sub.getSecretPrev() != null && sub.getSecretPrevExpire() != null
                && sub.getSecretPrevExpire().isAfter(LocalDateTime.now())
                ? publisher.decryptSecret(sub.getSecretPrev()) : null;
        String signature = WebhookSignatureService.sign(secret, payload, prev);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Wenqu-Event-Id", eventId);
        headers.put("X-Wenqu-Delivery-Id", deliveryId);
        headers.put("X-Wenqu-Attempt", "1");
        headers.put("X-Wenqu-Timestamp", String.valueOf(java.time.Instant.now().getEpochSecond()));
        headers.putAll(WebhookDeliveryWorker.decodeCustomHeaders(sub.getCustomHeaders()));
        OutboundWebhook.Receipt r = OutboundWebhook.post(new OutboundWebhook.PostCall(
                new OutboundWebhook.PostRequest(sub.getUrl().trim(), WebhookEventPublisher.EVENT_TEST,
                        headers, secret, payload),
                new OutboundWebhook.PostOptions(signature, true)));
        testSupport.record(new WebhookTestSupport.TestDelivery(
                sub, agentId, deliveryId, eventId, payload, r));
        access.audit().record("[AUDIT] 发送回调测试 operator={} agentId={} subscriptionId={} status={}",
                RequestUser.uid(), agentId, subId, r.status());
        return new TestResult(r.status() == null ? 0 : r.status(), r.error(), r.durationMs(), signature);
    }

    public boolean hasAny(String agentId) {
        return agentId != null && subscriptionMapper.selectCount(
                new LambdaQueryWrapper<WebhookSubscription>()
                        .eq(WebhookSubscription::getAgentId, agentId)) > 0;
    }

    private void manageable(String agentId) {
        access.ensureManageable(agentId);
    }

    private WebhookSubscription mustOwn(String agentId, String subId) {
        WebhookSubscription sub = subscriptionMapper.selectById(subId);
        if (sub == null || !agentId.equals(sub.getAgentId())){
            throw new BizException(404, "回调订阅不存在");
        }
        return sub;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    /** 订阅写请求（新建/编辑共用，null 字段=不修改或沿用旧值） */
    public record SaveCmd(String name, String url, String secret, Boolean enabled,
                          List<String> events, List<String> sources,
                          Map<String, String> customHeaders) {
    }}
