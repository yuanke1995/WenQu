package com.wenqu.ai.service.webhook;

import java.time.Instant;
import com.wenqu.ai.util.OutboundWebhook;

/**
 * 外部回调签名 v2：{@code t=<unix秒>,v1=<hex(HMAC-SHA256(secret, t + "." + rawBody))>}
 * 防重放；密钥轮换窗口内生成两个 v1 值（当前 + 旧密钥），接收方任一匹配即通过。
 *
 * @author yuanke
 */
public final class WebhookSignatureService {

    /** v2 时间戳容差（秒），接收方按同一口径验证 */
    public static final long TIMESTAMP_TOLERANCE_SEC = 300L;

    private WebhookSignatureService() {
    }

    /** 生成签名头值；secret 为空时不签名 */
    public static String sign(String secret, String rawBody, String prevSecret) {
        if (secret == null || secret.isBlank()){ return null; }
        try {
            String timestamp = String.valueOf(Instant.now().getEpochSecond());
            StringBuilder header = new StringBuilder("t=").append(timestamp);
            header.append(",v1=").append(hmac(secret, timestamp + "." + rawBody));
            if (prevSecret != null && !prevSecret.isBlank()) {
                header.append(",v1=").append(hmac(prevSecret, timestamp + "." + rawBody));
            }
            return header.toString();
        } catch (Exception e) {
            throw new IllegalStateException("回调签名计算失败", e);
        }
    }

    /** 验签（供单测/本地自检；接收方按同口径实现） */
    public static boolean verify(String header, String secret, String rawBody, long nowEpochSec) {
        if (header == null || secret == null || secret.isBlank() || rawBody == null){ return false; }
        try {
            String t = null;
            java.util.List<String> sigs = new java.util.ArrayList<>();
            for (String seg : header.split(",")) {
                int eq = seg.indexOf('=');
                if (eq <= 0){ continue; }
                String key = seg.substring(0, eq).trim();
                String value = seg.substring(eq + 1).trim();
                if ("t".equals(key)){ t = value; }
                else if ("v1".equals(key)){ sigs.add(value); }
            }
            if (t == null || sigs.isEmpty()){ return false; }
            long ts = Long.parseLong(t);
            if (Math.abs(nowEpochSec - ts) > TIMESTAMP_TOLERANCE_SEC){ return false; }
            String expected = hmac(secret, ts + "." + rawBody);
            for (String sig : sigs) {
                if (java.security.MessageDigest.isEqual(
                        sig.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        expected.getBytes(java.nio.charset.StandardCharsets.UTF_8))){ return true; }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /** 复用 OutboundWebhook 的 HMAC-SHA256 计算，保持单一真相源 */
    private static String hmac(String secret, String body) throws Exception {
        return OutboundWebhook.hmacSha256Hex(secret, body);
    }
}
