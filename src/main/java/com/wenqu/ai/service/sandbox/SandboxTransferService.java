package com.wenqu.ai.service.sandbox;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.sandbox.ProvisionerSandboxBackend;
import com.wenqu.ai.sandbox.SandboxFsBackend;
import com.wenqu.ai.service.ProjectFileService;
import com.wenqu.ai.service.SandboxService;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.util.RequestUser;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 沙盒与宿主文件下载（字节流响应适配）。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SandboxTransferService {
    private final SandboxAccessGuard guard;
    private final SandboxService sandboxService;
    private final ProjectFileService projectFileService;
    private final SessionService sessionService;

    public Object download(String sessionId, String path, HttpServletResponse response) {
        if (!guard.enabled()) {
            return ResultJson.error("沙盒未开启");
        }
        String uid = RequestUser.uid();
        try {
            ProvisionerSandboxBackend backend = sandboxService.backendIfPresent(sessionId, uid);
            List<SandboxFsBackend.DownloadResult> results = backend.downloadFiles(List.of(path));
            SandboxFsBackend.DownloadResult r = results == null || results.isEmpty() ? null : results.get(0);
            if (r == null || r.hasError() || r.content == null) {
                return ResultJson.error("下载失败：" + (r == null ? "文件不存在" : r.error));
            }
            String filename = path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
            String encoded = URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20");
            response.setContentType("application/octet-stream");
            response.setHeader("Content-Disposition",
                    "attachment; filename=\"" + encoded + "\"; filename*=UTF-8''" + encoded);
            response.setContentLength(r.content.length);
            response.getOutputStream().write(r.content);
            response.getOutputStream().flush();
            return null;
        } catch (Exception e) {
            log.debug("[SANDBOX] 下载失败 (session={}, path={}): {}", sessionId, path, e.getMessage());
            return ResultJson.error("下载失败：" + (e.getMessage() == null ? "沙盒不可用" : e.getMessage()));
        }
    }

    public Object downloadFile(String sessionId, String path, HttpServletResponse response) {
        if (!guard.fileApiEnabled(sessionId)) {
            return ResultJson.error("沙盒未开启");
        }
        String uid = RequestUser.uid();
        try {
            sessionService.assertOwned(sessionId, uid);
            ProjectFileService.Download d = projectFileService.downloadSessionFile(uid, sessionId, path);
            String encoded = URLEncoder.encode(d.name(), StandardCharsets.UTF_8).replace("+", "%20");
            response.setContentType("application/octet-stream");
            response.setHeader("Content-Disposition",
                    "attachment; filename=\"" + encoded + "\"; filename*=UTF-8''" + encoded);
            response.setContentLengthLong(d.size());
            d.writer().writeTo(response.getOutputStream());
            response.getOutputStream().flush();
            return null;
        } catch (BizException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return ResultJson.error(503, e.getMessage());
        } catch (IOException e) {
            log.warn("[SANDBOX] 会话文件下载失败 session={} path={}: {}", sessionId, path, e.getMessage());
            return ResultJson.error("下载失败：" + e.getMessage());
        }
    }
}
