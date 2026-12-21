package com.wenqu.ai.parser.ocr;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/**
 * MinerU HTTP 交互（从 {@link MinerUOcrEngine} 抽出）：健康检查、multipart 请求构造与发送。
 */
final class MinerUHttpClient {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private MinerUHttpClient() {
    }

    /** 健康检查：GET {base}/openapi.json，200 且 paths 含 /file_parse = 可用。 */
    static OcrEngine.EngineHealth probe(String base) {
        if (base.isEmpty()) {
            return OcrEngine.EngineHealth.unconfigured("未配置服务地址（环境变量 OCR_MINERU_URI 为空）");
        }
        try {
            HttpResponse<String> resp = HTTP.send(HttpRequest.newBuilder(URI.create(base + "/openapi.json"))
                    .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return OcrEngine.EngineHealth.unreachable("MinerU 服务响应异常: HTTP " + resp.statusCode()
                        + "（" + base + "），请确认服务已启动");
            }
            JSONObject openapi = JSON.parseObject(resp.body());
            JSONObject paths = openapi == null ? null : openapi.getJSONObject("paths");
            if (paths == null || !paths.containsKey("/file_parse")) {
                return OcrEngine.EngineHealth.unreachable(
                        "MinerU 服务缺少 /file_parse 端点（" + base + "），疑似版本不兼容");
            }
            return OcrEngine.EngineHealth.ok();
        } catch (ConnectException e) {
            return OcrEngine.EngineHealth.unreachable(
                    "MinerU 服务无法连接（" + base + "），请确认服务已启动、地址与 parse.ocrMineruUri 一致");
        } catch (HttpTimeoutException e) {
            return OcrEngine.EngineHealth.timeout("MinerU 服务健康检查超时（" + base + "）");
        } catch (Exception e) {
            return OcrEngine.EngineHealth.unreachable("MinerU 健康检查失败: " + e.getMessage());
        }
    }

    /** POST {url} multipart/form-data（files + 表单字段），返回原始字节响应。 */
    static HttpResponse<byte[]> sendParse(String url, String fileName, byte[] fileContent,
                                          Map<String, String> fields, Duration timeout)
            throws IOException, InterruptedException {
        String boundary = "----WenQuBoundary" + UUID.randomUUID().toString().replace("-", "");
        byte[] body = buildMultipartBody(fileName, fileContent, fields, boundary);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        return HTTP.send(req, HttpResponse.BodyHandlers.ofByteArray());
    }

    /**
     * 构造 multipart/form-data 请求体（RFC 7578；boundary 随机）。
     * 字段顺序：普通表单字段在前、文件在后（与新栈 HttpUtil 同语义）。
     * ByteArrayOutputStream.writeBytes 不抛 IOException，无需 try/catch。
     */
    static byte[] buildMultipartBody(String fileName, byte[] fileContent,
                                     Map<String, String> fields, String boundary) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Map.Entry<String, String> e : fields.entrySet()) {
            out.writeBytes(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.writeBytes(("Content-Disposition: form-data; name=\"" + e.getKey() + "\"\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.writeBytes(e.getValue().getBytes(StandardCharsets.UTF_8));
            out.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
        }
        out.writeBytes(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.writeBytes(("Content-Disposition: form-data; name=\"files\"; filename=\"" + fileName + "\"\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.writeBytes("Content-Type: application/pdf\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        out.writeBytes(fileContent);
        out.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
        out.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }
}
