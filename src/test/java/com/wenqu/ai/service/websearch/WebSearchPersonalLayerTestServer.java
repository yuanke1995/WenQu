package com.wenqu.ai.service.websearch;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import com.sun.net.httpserver.HttpServer;

/** {@link WebSearchPersonalLayerTest} 的假 HTTP 端点与响应录制。 */
final class WebSearchPersonalLayerTestServer {

    private static HttpServer server;

    private WebSearchPersonalLayerTestServer() {
    }

    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            WebSearchPersonalLayerTest.LAST_AUTH.set(
                    ex.getRequestHeaders().getFirst("Authorization") == null
                            ? "" : ex.getRequestHeaders().getFirst("Authorization"));
            WebSearchPersonalLayerTest.LAST_BODY.set(
                    new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            WebSearchPersonalLayerTest.LAST_QUERY.set(
                    ex.getRequestURI().getRawQuery() == null ? "" : ex.getRequestURI().getRawQuery());
            byte[] resp = """
                    {"results":[{"title":"平台内置结果","url":"https://sx.example.com/1","content":"摘要"}]}
                    """.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, resp.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(resp);
            }
        });
        server.start();
    }

    static void stopServer() {
        server.stop(0);
    }

    static String base() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    static void serveMine() {
        server.createContext("/mine", ex -> {
            WebSearchPersonalLayerTest.LAST_AUTH.set(
                    ex.getRequestHeaders().getFirst("Authorization") == null
                            ? "" : ex.getRequestHeaders().getFirst("Authorization"));
            WebSearchPersonalLayerTest.LAST_BODY.set(
                    new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] resp = """
                    {"search_result":[{"title":"个人厂商结果","link":"https://mine.example.com/1","content":"个人摘要"}]}
                    """.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, resp.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(resp);
            }
        });
    }

    static void serveMulti() {
        server.createContext("/multi", ex -> {
            WebSearchPersonalLayerTest.LAST_BODY.set(
                    new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] resp = """
                    {"results":[
                      {"title":"A","url":"https://a.example.com/1","content":"a"},
                      {"title":"B","url":"https://b.example.com/2","content":"b"},
                      {"title":"C","url":"https://c.example.com/3","content":"c"}]}
                    """.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, resp.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(resp);
            }
        });
    }

    static void serveMultiQuery() {
        server.createContext("/multi-query", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String q = body.contains("人工智能") ? "人工智能" : "大模型";
            String host = q.equals("人工智能") ? "ai" : "llm";
            byte[] resp = ("{\"results\":["
                    + "{\"title\":\"" + q + "进展\",\"url\":\"https://dup.example.com/1\",\"content\":\""
                    + q + "\"},"
                    + "{\"title\":\"" + q + "发布\",\"url\":\"https://" + host
                    + ".example.com/2\",\"content\":\"" + q + "\"}]}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, resp.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(resp);
            }
        });
    }

}
