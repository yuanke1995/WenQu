package com.wenqu.ai.service.workflow;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.util.SsrfGuard;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * HTTP 出站（从 {@link WorkflowHttpNode} 抽出）：手动逐跳重定向 + 每跳 SSRF 校验 + 体积上限。
 *
 * <p>为什么手动跟进：{@code HttpClient.Redirect.ALWAYS} 只在首跳做一次校验，后续跳转到内网就绕过了。
 * 每跳重新过 {@link SsrfGuard} 是唯一能挡住「公网 URL 302 到 169.254.169.254」的写法。
 */
final class WorkflowHttpFetcher {

    private static final int MAX_REDIRECT_HOPS = 5;
    private static final int MAX_HTTP_BODY_BYTES = 2 * 1024 * 1024;   // 响应体读取上限（超限拒绝，防拖垮实例）

    /** 抓取结果（status/contentType/body）。 */
    record Result(int status, String contentType, String body) {
    }

    /** HTTP 取数请求包：节点/目标地址/方法/头/请求体/超时/报错脱敏器。 */
    record FetchReq(String nodeId, URI uri, String method, Map<String, String> headers, String reqBody,
                    int timeoutMs, java.util.function.UnaryOperator<String> redact) {
    }

    /**
     * @param redact 报错脱敏（调用方的凭据解析器；这里不持有凭据）
     */
    Result fetch(FetchReq req) {
        String nodeId = req.nodeId();
        URI uri = req.uri();
        String method = req.method();
        Map<String, String> headers = req.headers();
        String reqBody = req.reqBody();
        int timeoutMs = req.timeoutMs();
        java.util.function.UnaryOperator<String> redact = req.redact();
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)   // 明文 http 的 h2c 升级坑，钉死 HTTP/1.1
                .connectTimeout(Duration.ofMillis(timeoutMs))
                .followRedirects(HttpClient.Redirect.NEVER)   // 手动逐跳：每跳都过 SSRF 校验
                .build();
        URI current = uri;
        for (int hop = 0; hop <= MAX_REDIRECT_HOPS; hop++) {
            SsrfGuard.requirePublicHost(current);
            HttpResponse<byte[]> resp = send(client, req, current);
            int status = resp.statusCode();
            if (status >= 300 && status < 400) {
                String location = resp.headers().firstValue("Location").orElse(null);
                if (location == null || location.isBlank()) {
                    throw new BizException("节点「" + nodeId + "」重定向缺少 Location（HTTP " + status + "）");
                }
                current = current.resolve(location.trim());
                continue;
            }
            String contentType = resp.headers().firstValue("Content-Type").orElse("");
            byte[] raw = resp.body();
            if (raw != null && raw.length > MAX_HTTP_BODY_BYTES) {
                throw new BizException("节点「" + nodeId + "」响应体超过 2MB 上限，已拒绝");
            }
            return new Result(status, contentType, raw == null ? "" : new String(raw, StandardCharsets.UTF_8));
        }
        throw new BizException("节点「" + nodeId + "」重定向超过 " + MAX_REDIRECT_HOPS + " 次，已停止跟进");
    }

    private static HttpResponse<byte[]> send(HttpClient client, FetchReq spec, URI target) {
        String nodeId = spec.nodeId();
        String method = spec.method();
        String reqBody = spec.reqBody();
        HttpRequest.Builder rb = HttpRequest.newBuilder(target).timeout(Duration.ofMillis(spec.timeoutMs()));
        spec.headers().forEach(rb::header);
        HttpRequest req = ("GET".equals(method) || reqBody == null)
                ? rb.method(method, HttpRequest.BodyPublishers.noBody()).build()
                : rb.method(method, HttpRequest.BodyPublishers.ofString(reqBody)).build();
        try {
            return client.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException("节点「" + nodeId + "」HTTP 请求被中断");
        } catch (java.io.IOException e) {
            throw new BizException("节点「" + nodeId + "」HTTP 请求失败：" + spec.redact().apply(e.getMessage()));
        }
    }
}
