package com.wenqu.ai.util;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import com.wenqu.ai.common.BizException;
import lombok.extern.slf4j.Slf4j;

/**
 * 出站 webhook 投递的<b>唯一出口</b>（收编自 WorkflowService.postCallback，智能体轮终回调共用同一份）：
 * HMAC-SHA256 签名头、事件名头、10s 超时、URL 校验（scheme + SSRF）。
 * <p>
 * 为什么收编：工作流运行终态回调与智能体轮终回调是同一个「带签名通知外部系统」的动作，
 * 各写一份迟早漂移（签名头名、超时、SSRF 口径三处最容易各改各的）。调用方只带
 * 事件名与业务头，签名与超时这里定死。
 * <p>
 * 失败语义由调用方定：工作流回调是 fire-and-forget（失败仅告警），智能体轮终回调有
 * 持久化重试（c_ai_webhook_delivery）——本类只返回结果，不做重试决策。
 *
 * @author yuanke
 */
@Slf4j
public final class OutboundWebhook {

    /** 出站超时（与迁移前工作流回调的 10s 同值） */
    public static final int TIMEOUT_MS = 10_000;

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private OutboundWebhook() {
    }

    /** 出站 POST：{@code X-Wenqu-Signature} 由外部回调的签名服务生成并放入 options */
    /** 一次投递的结果：error 非空 = 传输层失败（超时/连接拒绝等）；status 非空 = 对端应答码 */
    public record Receipt(Integer status, String error, String body, long durationMs) {
        public boolean ok() {
            return error == null && status != null && status >= 200 && status < 300;
        }

        public Receipt(Integer status, String error) {
            this(status, error, null, 0L);
        }
    }

    /**
     * 出站 POST：{@code X-Wenqu-Event}=事件名，签名头由调用方通过 {@link PostOptions} 传入。
     */
    public static Receipt post(String url, String event, Map<String, String> extraHeaders,
                               String secret, String body) {
        return post(new PostCall(new PostRequest(url, event, extraHeaders, secret, body),
                PostOptions.DEFAULT));
    }

    /** 扩展出站选项（自定义签名头与响应体采样） */
    public record PostOptions(String signatureHeader, boolean captureBody) {
        public static final PostOptions DEFAULT = new PostOptions(null, false);
    }

    /** 出站请求包（避免参数超过 5 个） */
    public record PostRequest(String url, String event, Map<String, String> headers,
                              String secret, String body) {
    }

    /** 请求 + 扩展选项（避免 6 参数方法） */
    public record PostCall(PostRequest request, PostOptions options) {
    }

    public static Receipt post(PostCall call) {
        PostRequest req = call.request();
        PostOptions opt = call.options() == null ? PostOptions.DEFAULT : call.options();
        long start = System.nanoTime();
        try {
            SsrfGuard.requirePublicHost(URI.create(req.url().trim()));
            HttpRequest httpReq = buildRequest(req, opt);
            // 硬超时：JDK HttpClient 的请求级 timeout 在网络静默丢弃时不总生效，这里再压一道
            // get(timeout) 保证投递线程永不无限阻塞（定时任务单线程被占死的先例）。
            java.util.concurrent.CompletableFuture<HttpResponse<String>> future =
                    CLIENT.sendAsync(httpReq, HttpResponse.BodyHandlers.ofString());
            HttpResponse<String> resp;
            try {
                resp = future.get(TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException te) {
                future.cancel(true);
                return new Receipt(null, "request timeout", null,
                        (System.nanoTime() - start) / 1_000_000L);
            }
            String respBody = opt.captureBody() ? resp.body() : null;
            if (respBody != null && respBody.length() > 1000){ respBody = respBody.substring(0, 1000); }
            return new Receipt(resp.statusCode(), null, respBody,
                    (System.nanoTime() - start) / 1_000_000L);
        } catch (Exception e) {
            return new Receipt(null, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(),
                    null, (System.nanoTime() - start) / 1_000_000L);
        }
    }

    private static HttpRequest buildRequest(PostRequest req, PostOptions opt) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(req.url()))
                .timeout(Duration.ofMillis(TIMEOUT_MS))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("User-Agent", "WenQu-Webhook/2.0")
                .header("X-Wenqu-Event", req.event())
                .POST(HttpRequest.BodyPublishers.ofString(req.body(), StandardCharsets.UTF_8));
        if (req.headers() != null) {
            for (Map.Entry<String, String> h : req.headers().entrySet()) {
                if (h.getKey() != null && h.getValue() != null){ b.header(h.getKey(), h.getValue()); }
            }
        }
        String sig = opt.signatureHeader();
        if (sig != null){ b.header("X-Wenqu-Signature", sig); }
        return b.build();
    }

    /** HMAC-SHA256 十六进制签名（签的是 body 原文字节，与签名头同源） */
    public static String hmacSha256Hex(String secret, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * 回调地址校验：http/https + 过 SSRF（内网地址拒绝，与工作流 HTTP 节点同口径）。
     * 保存期调用（fail-loud）；投递期 {@link #post} 还会再校验一次并禁止自动跟随重定向，
     * 防止存量脏数据或 302 跳转绕过。
     */
    public static void assertUrl(String url) {
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (Exception e) {
            throw new BizException("回调地址不是合法 URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new BizException("回调地址必须以 http:// 或 https:// 开头");
        }
        try {
            SsrfGuard.requirePublicHost(uri);
        } catch (BizException e) {
            throw new BizException("回调地址不允许指向内网：" + e.getMessage());
        }
    }
}
