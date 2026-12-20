package com.wenqu.ai.service.sandbox;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SandboxDeliverFileRequest;
import com.wenqu.ai.service.ArtifactService;
import com.wenqu.ai.service.ProjectFileService;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Map;

/** 沙盒文件取回为产物：落盘 + 登记 + 实时下发产物卡片。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SandboxDeliverService {
    private final SandboxAccessGuard guard;
    private final ProjectFileService projectFileService;
    private final SessionService sessionService;
    private final ArtifactService artifactService;

    public ResultJson deliverFile(SandboxDeliverFileRequest body) {
        String sessionId = str(body == null ? null : body.getSessionId());
        String path = str(body == null ? null : body.getPath());
        if (!guard.fileApiEnabled(sessionId)) {
            return ResultJson.error("沙盒未开启");
        }
        String uid = RequestUser.uid();
        if (sessionId.isBlank() || path.isBlank()) {
            return ResultJson.error("缺少会话或文件路径");
        }
        try {
            sessionService.assertOwned(sessionId, uid);
            ProjectFileService.Download d = projectFileService.downloadSessionFile(uid, sessionId, path);
            if (d.size() > 2L * 1024 * 1024) {
                return ResultJson.error(400, "文件超过 2MB，产物交付上限是 1MB；请压缩或换一份");
            }
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            d.writer().writeTo(buf);
            String desc = str(body == null ? null : body.getDescription());
            Map<String, Object> info = artifactService.writeBytes(sessionId, d.name(),
                    buf.toByteArray(), desc.isBlank() ? null : desc.strip());
            artifactService.publish(sessionId, "artifact", JSON.toJSONString(info));
            log.info("[SANDBOX] 沙盒文件已取回为产物 session={} file={} size={}",
                    sessionId, info.get("filename"), info.get("size"));
            return ResultJson.ok(info);
        } catch (BizException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return ResultJson.error(503, e.getMessage());
        } catch (IOException e) {
            log.warn("[SANDBOX] 沙盒文件取回失败 session={} path={}: {}", sessionId, path, e.getMessage());
            return ResultJson.error("取回失败：" + e.getMessage());
        }
    }

    private static String str(String v) {
        return v == null ? "" : v;
    }
}
