package com.wenqu.ai.service.sandbox;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SandboxDeliverFileRequest;
import com.wenqu.ai.service.agents.ArtifactService;
import com.wenqu.ai.service.workspace.WorkspaceFileService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.sandbox.SandboxDeliverResultVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 沙盒文件取回为产物：落盘 + 登记 + 实时下发产物卡片。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SandboxDeliverService {
    private final SandboxAccessGuard guard;
    private final WorkspaceFileService projectFileService;
    private final SessionService sessionService;
    private final ArtifactService artifactService;

    public ResultJson<SandboxDeliverResultVo> deliverFile(SandboxDeliverFileRequest body) {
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
            WorkspaceFileService.Download d = projectFileService.downloadSessionFile(uid, sessionId, path);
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
            return ResultJson.ok(deliverVo(info));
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

    /** 产物写入回包（Map）→ 交付视图。 */
    private static SandboxDeliverResultVo deliverVo(Map<String, Object> info) {
        return new SandboxDeliverResultVo(
                text(info, "id"),
                text(info, "url"),
                text(info, "filename"),
                text(info, "ext"),
                text(info, "preview"),
                info.get("size") instanceof Number n ? n.intValue() : null,
                text(info, "description"));
    }

    private static String text(Map<String, Object> info, String key) {
        Object v = info.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static String str(String v) {
        return v == null ? "" : v;
    }
}
