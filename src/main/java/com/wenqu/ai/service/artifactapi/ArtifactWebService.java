package com.wenqu.ai.service.artifactapi;

import com.wenqu.ai.dto.ArtifactBatchRequest;
import com.wenqu.ai.dto.ArtifactProjectRequest;
import com.wenqu.ai.dto.ArtifactRenameRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ArtifactService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 产物接口编排：归属取当前登录人，批量/下载打包/错误包络在这里统一处理。 */
@Service
@RequiredArgsConstructor
public class ArtifactWebService {

    private final ArtifactService artifactService;

    public ResultJson list(String keyword, String projectId, String kind,
                           String timeRange, Boolean expiring, String sort) {
        return ResultJson.ok(artifactService.list(RequestUser.uid(), keyword, projectId,
                kind, timeRange, expiring, sort));
    }

    public ResultJson stats() {
        return ResultJson.ok(artifactService.stats(RequestUser.uid()));
    }

    public ResultJson moveProject(String id, ArtifactProjectRequest body) {
        try {
            String pid = body == null ? null : body.getProjectId();
            artifactService.moveProject(RequestUser.uid(), id, pid);
            return ResultJson.ok(null, "已移动");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson rename(String id, ArtifactRenameRequest body) {
        try {
            String displayName = body == null ? null : body.getDisplayName();
            return ResultJson.ok(artifactService.rename(RequestUser.uid(), id, displayName), "已保存");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson moveProjectBatch(ArtifactBatchRequest req) {
        if (req == null || req.getIds() == null || req.getIds().isEmpty()) {
            return ResultJson.error("未选择要移动的产物");
        }
        try {
            return ResultJson.ok(artifactService.moveProjectBatch(
                    RequestUser.uid(), req.getIds(), req.getProjectId()), "已移动");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ZipDownload prepareZipDownload(ArtifactBatchRequest req) {
        if (req == null || req.getIds() == null || req.getIds().isEmpty()) {
            throw new IllegalArgumentException("未选择要下载的产物");
        }
        ArtifactService.ZipPlan plan = artifactService.prepareZip(RequestUser.uid(), req.getIds());
        String filename = "artifacts-" + LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")) + ".zip";
        return new ZipDownload(filename, plan);
    }

    public void writeZip(ArtifactService.ZipPlan plan, OutputStream out) throws IOException {
        artifactService.writeZip(plan, out);
    }

    public ResultJson delete(String id) {
        try {
            boolean ok = artifactService.softDelete(id, RequestUser.uid());
            return ok ? ResultJson.ok(null, "已删除") : ResultJson.error("产物不存在或已删除");
        } catch (IllegalArgumentException e) {
            return ResultJson.error(403, e.getMessage());
        }
    }

    public ResultJson refreshSign(ArtifactBatchRequest req) {
        if (req == null || req.getIds() == null || req.getIds().isEmpty()) {
            return ResultJson.error("缺少产物 id");
        }
        return ResultJson.ok(artifactService.refreshSignatures(RequestUser.uid(), req.getIds()));
    }

    public ResultJson content(String id) {
        try {
            return ResultJson.ok(artifactService.readContent(RequestUser.uid(), id));
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        }
    }

    public ResultJson deleteBatch(ArtifactBatchRequest req) {
        if (req == null || req.getIds() == null || req.getIds().isEmpty()) {
            return ResultJson.error("未选择要删除的产物");
        }
        int deleted = 0;
        List<String> skipped = new ArrayList<>();
        for (String id : req.getIds()) {
            try {
                if (artifactService.softDelete(id, RequestUser.uid())) {
                    deleted++;
                } else {
                    skipped.add(id);
                }
            } catch (IllegalArgumentException e) {
                skipped.add(id);
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("deleted", deleted);
        data.put("skipped", skipped);
        return ResultJson.ok(data, "已删除 " + deleted + " 项");
    }

    public record ZipDownload(String filename, ArtifactService.ZipPlan plan) {
    }
}
