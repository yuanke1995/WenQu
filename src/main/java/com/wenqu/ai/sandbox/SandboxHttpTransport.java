package com.wenqu.ai.sandbox;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.UUID;
import com.alibaba.fastjson2.JSONObject;

/**
 * 沙盒 runtime 的 HTTP 传输层（从 {@link AgentSandboxRuntimeClient} 抽出）。
 *
 * <p>只负责把请求发出去、把错误包成 {@link SandboxProvisionerException}、以及 multipart / 下载流
 * 的字节搬运；业务语义（成功判定、状态码语义、结果对象组装）留在客户端。
 */
final class SandboxHttpTransport {

    private static final String DOWNLOAD_PATH = "/v1/file/download";
    private static final String UPLOAD_PATH = "/v1/file/upload";

    /** 沙盒 runtime 的连接池与线程池由全进程共享（HttpClient 线程安全）。 */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            // 显式固定 HTTP/1.1，理由同 SandboxProvisionerClient：runtime 服务同为 uvicorn 系，
            // 默认 HTTP/2 的 h2c 升级请求会被拒绝且 body 被丢。
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private final String baseUrl;
    private final String authHeader;
    private final Duration defaultTimeout;

    SandboxHttpTransport(String sandboxUrl, String token, Duration defaultTimeout) {
        this.baseUrl = (sandboxUrl == null ? "" : sandboxUrl.strip()).replaceAll("/+$", "");
        this.authHeader = "Bearer " + token;
        this.defaultTimeout = defaultTimeout;
    }

    JSONObject postJson(String path, JSONObject body, Duration timeout) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .header("Authorization", authHeader)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toJSONString(), StandardCharsets.UTF_8));
        applyTimeout(builder, timeout == null ? defaultTimeout : timeout);
        return unwrap(sendString(builder.build(), path));
    }

    Iterable<byte[]> download(String path, Duration timeout) {
        String url = baseUrl + DOWNLOAD_PATH + "?path="
                + URLEncoder.encode(path, StandardCharsets.UTF_8);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Authorization", authHeader)
                .GET();
        applyTimeout(builder, timeout == null ? defaultTimeout : timeout);
        HttpResponse<InputStream> response;
        try {
            response = HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException exc) {
            throw new SandboxProvisionerException("failed to download sandbox file " + path, exc);
        } catch (InterruptedException exc) {
            Thread.currentThread().interrupt();
            throw new SandboxProvisionerException("failed to download sandbox file " + path, exc);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw apiError(response.statusCode(), drain(response.body()));
        }
        return new SandboxDownloadStream(response.body());
    }

    JSONObject uploadMultipart(File source, String path) {
        byte[] payload;
        try {
            payload = Files.readAllBytes(source.toPath());
        } catch (IOException exc) {
            throw new SandboxProvisionerException("failed to read upload source " + source, exc);
        }
        // multipart/form-data 手工拼装（对应 SDK 的 force_multipart=True：file 文件段 + path 表单段）。
        String boundary = "----WenquSandboxBoundary" + UUID.randomUUID().toString().replace("-", "");
        String fileName = source.getName();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try {
            if (path != null) {
                buffer.write(("--" + boundary + "\r\n"
                        + "Content-Disposition: form-data; name=\"path\"\r\n\r\n"
                        + path + "\r\n").getBytes(StandardCharsets.UTF_8));
            }
            buffer.write(("--" + boundary + "\r\n"
                    + "Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n"
                    + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            buffer.write(payload);
            buffer.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException exc) {
            throw new SandboxProvisionerException("failed to encode upload payload for " + fileName, exc);
        }
        String url = baseUrl + UPLOAD_PATH;
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Authorization", authHeader)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(buffer.toByteArray()));
        applyTimeout(builder, defaultTimeout);
        return unwrap(sendString(builder.build(), "upload " + fileName));
    }

    private String sendString(HttpRequest request, String label) {
        try {
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw apiError(response.statusCode(), response.body());
            }
            return response.body();
        } catch (IOException exc) {
            throw new SandboxProvisionerException("sandbox runtime request failed: " + label, exc);
        } catch (InterruptedException exc) {
            Thread.currentThread().interrupt();
            throw new SandboxProvisionerException("sandbox runtime request interrupted: " + label, exc);
        }
    }

    private static JSONObject unwrap(String body) {
        if (body == null || body.isEmpty()) {
            return new JSONObject();
        }
        JSONObject parsed;
        try {
            parsed = JSONObject.parseObject(body);
        } catch (RuntimeException exc) {
            throw new SandboxProvisionerException("invalid sandbox runtime response: " + body, exc);
        }
        return parsed == null ? new JSONObject() : parsed;
    }

    /**
     * 构造与 SDK {@code ApiError.__str__} 同形的异常消息。
     *
     * <p><b>格式不可改</b>：上层以 {@code "status_code: 404"} 子串判定文件不存在。
     */
    private static SandboxProvisionerException apiError(int statusCode, String body) {
        return new SandboxProvisionerException(
                "headers: {}, status_code: " + statusCode + ", body: " + (body == null ? "" : body));
    }

    private static void applyTimeout(HttpRequest.Builder builder, Duration timeout) {
        if (timeout != null && !timeout.isZero() && !timeout.isNegative()) {
            builder.timeout(timeout);
        }
    }

    private static String drain(InputStream stream) {
        try (InputStream closeable = stream) {
            return new String(closeable.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exc) {
            return "";
        }
    }
}
