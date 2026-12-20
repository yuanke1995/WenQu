package com.wenqu.ai.service.sandbox;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.sandbox.ProvisionerSandboxBackend;
import com.wenqu.ai.sandbox.SandboxFsBackend;
import com.wenqu.ai.service.ProjectFileService;
import com.wenqu.ai.service.SandboxService;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.project.ProjectSessionFilesVo;
import com.wenqu.ai.vo.sandbox.SandboxEntryVo;
import com.wenqu.ai.vo.sandbox.SandboxStateVo;
import com.wenqu.ai.vo.sandbox.SandboxTreeVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 沙盒只读浏览：状态、列目录（容器内）、会话目录文件清单（宿主侧读口）。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SandboxQueryService {
    private final SandboxAccessGuard guard;
    private final SandboxService sandboxService;
    private final ProjectFileService projectFileService;
    private final SessionService sessionService;

    public ResultJson<SandboxStateVo> state(String sessionId) {
        if (!guard.enabled()) {
            return ResultJson.error("沙盒未开启");
        }
        String uid = RequestUser.uid();
        return ResultJson.ok(new SandboxStateVo(
                sandboxService.available(sessionId, uid), sandboxService.userDataRoot()));
    }

    public ResultJson<SandboxTreeVo> tree(String sessionId, String path) {
        if (!guard.enabled()) {
            return ResultJson.error("沙盒未开启");
        }
        String uid = RequestUser.uid();
        if (!sandboxService.available(sessionId, uid)) {
            return ResultJson.ok(availableFalse());
        }
        try {
            ProvisionerSandboxBackend backend = sandboxService.backendIfPresent(sessionId, uid);
            String dir = path == null || path.isBlank() ? sandboxService.userDataRoot() : path;
            SandboxFsBackend.LsResult r = backend.ls(dir);
            if (r.hasError()) {
                return ResultJson.error("列举失败：" + r.error);
            }
            List<SandboxEntryVo> entries = new ArrayList<>();
            if (r.entries != null) {
                for (SandboxFsBackend.FsEntry e : r.entries) {
                    entries.add(new SandboxEntryVo(e.path, e.isDir, e.size));
                }
            }
            return ResultJson.ok(new SandboxTreeVo(true, dir, entries));
        } catch (Exception e) {
            log.debug("[SANDBOX] 浏览目录失败 (session={}): {}", sessionId, e.getMessage());
            return ResultJson.ok(availableFalse());
        }
    }

    public ResultJson<ProjectSessionFilesVo> files(String sessionId) {
        if (!guard.fileApiEnabled(sessionId)) {
            return ResultJson.error("沙盒未开启");
        }
        String uid = RequestUser.uid();
        sessionService.assertOwned(sessionId, uid);
        try {
            return ResultJson.ok(projectFileService.listSessionFiles(uid, sessionId));
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return ResultJson.error(503, e.getMessage());
        }
    }

    private static SandboxTreeVo availableFalse() {
        return new SandboxTreeVo(false, null, null);
    }
}
