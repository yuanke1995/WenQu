package com.wenqu.ai.service.project;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.service.ProjectFileService;
import com.wenqu.ai.util.RequestUser;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 工作区文件流式下载（HTTP 响应适配：文件名编码、响应头、409/400 JSON 错误体）。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class ProjectDownloadService {

    private final ProjectFileService projectFileService;

    public void download(String id, String path, HttpServletResponse resp) throws IOException {
        ProjectFileService.Download d;
        try {
            d = projectFileService.download(RequestUser.uid(), id, path);
        } catch (IllegalArgumentException e) {
            writeJsonError(resp, 400, e.getMessage());
            return;
        } catch (IllegalStateException e) {
            writeJsonError(resp, 503, e.getMessage());
            return;
        }
        String encoded = URLEncoder.encode(d.name(), StandardCharsets.UTF_8).replace("+", "%20");
        resp.setStatus(200);
        resp.setContentType("application/octet-stream");
        resp.setHeader("Content-Disposition",
                "attachment; filename=\"" + encoded + "\"; filename*=UTF-8''" + encoded);
        if (d.size() <= Integer.MAX_VALUE) {
            resp.setContentLengthLong(d.size());
        }
        d.writer().writeTo(resp.getOutputStream());
        resp.getOutputStream().flush();
    }

    private static void writeJsonError(HttpServletResponse resp, int status, String msg) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json;charset=UTF-8");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("code", status);
        body.put("msg", msg);
        body.put("data", null);
        resp.getWriter().write(JSON.toJSONString(body));
    }
}
