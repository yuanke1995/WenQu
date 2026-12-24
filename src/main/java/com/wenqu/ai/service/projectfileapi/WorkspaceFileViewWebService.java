package com.wenqu.ai.service.workspacefileapi;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import com.wenqu.ai.service.retrieval.ImageUrlSigner;
import com.wenqu.ai.service.workspace.WorkspaceFileService;
import lombok.RequiredArgsConstructor;

/** 工作区文件签名地址校验与预览响应组装。 */
@Service
@RequiredArgsConstructor
public class WorkspaceFileViewWebService {

    private final WorkspaceFileService projectFileService;
    private final ImageUrlSigner imageUrlSigner;

    public ResponseEntity<byte[]> view(String token, HttpServletRequest request, String expireStr, String sig) {
        long expire = expireStr != null && expireStr.matches("\\d+") ? Long.parseLong(expireStr) : 0L;
        if (!imageUrlSigner.verify(request.getRequestURI(), expire, sig)) {
            return text(401, "预览链接无效或已过期");
        }
        try {
            WorkspaceFileService.ViewFile f = projectFileService.openView(token);
            String encoded = URLEncoder.encode(f.name(), StandardCharsets.UTF_8).replace("+", "%20");
            return ResponseEntity.ok()
                    .header("Content-Type", f.contentType())
                    .header("Content-Disposition", "inline; filename=\"" + encoded + "\"; filename*=UTF-8''" + encoded)
                    .header("Cache-Control", "no-store")
                    .body(f.bytes());
        } catch (IllegalArgumentException e) {
            return text(400, e.getMessage());
        } catch (IllegalStateException e) {
            return text(503, e.getMessage());
        }
    }

    private static ResponseEntity<byte[]> text(int status, String msg) {
        String body = msg == null || msg.isBlank() ? "预览失败" : msg;
        return ResponseEntity.status(status)
                .header("Content-Type", "text/plain; charset=UTF-8")
                .header("Cache-Control", "no-store")
                .body(body.getBytes(StandardCharsets.UTF_8));
    }
}
