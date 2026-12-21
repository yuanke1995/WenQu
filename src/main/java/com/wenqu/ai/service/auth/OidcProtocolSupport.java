package com.wenqu.ai.service.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

/**
 * OIDC 协议侧的传输辅助：discovery/token/userinfo 的 HTTP JSON 调用、查询串编码与 state 令牌生成。
 */
@Slf4j
final class OidcProtocolSupport {

    private final SecureRandom random = new SecureRandom();
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    JsonNode getJson(String url, Map<String, String> headers) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(30)).GET();
            headers.forEach(b::header);
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() / 100 != 2) {
                log.warn("[OIDC] GET {} 返回 {}：{}", url, r.statusCode(), brief(r.body()));
                return null;
            }
            return json.readTree(r.body());
        } catch (Exception e) {
            log.warn("[OIDC] GET {} 失败：{}", url, e.getMessage());
            return null;
        }
    }

    JsonNode postForm(String url, Map<String, String> form) {
        StringBuilder body = new StringBuilder();
        form.forEach((k, v) -> {
            if (body.length() > 0){ body.append('&'); }
            body.append(enc(k)).append('=').append(enc(v == null ? "" : v));
        });
        try {
            HttpRequest r = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = http.send(r, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() / 100 != 2) {
                log.warn("[OIDC] POST {} 返回 {}：{}", url, resp.statusCode(), brief(resp.body()));
                return null;
            }
            return json.readTree(resp.body());
        } catch (Exception e) {
            log.warn("[OIDC] POST {} 失败：{}", url, e.getMessage());
            return null;
        }
    }

    String newToken() {
        byte[] b = new byte[32];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static void appendQuery(StringBuilder q, String k, String v) {
        if (q.length() > 0){ q.append('&'); }
        q.append(enc(k)).append('=').append(enc(v == null ? "" : v));
    }

    static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    private static String brief(String body) {
        if (body == null){ return ""; }
        return body.length() > 300 ? body.substring(0, 300) : body;
    }
}
