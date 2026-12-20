package com.wenqu.ai.controller;

import com.wenqu.ai.dto.ArtifactBatchRequest;
import com.wenqu.ai.dto.ArtifactProjectRequest;
import com.wenqu.ai.dto.ArtifactRenameRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.artifactapi.ArtifactWebService;
import com.wenqu.ai.vo.artifact.ArtifactContentVo;
import com.wenqu.ai.vo.artifact.ArtifactDeleteBatchVo;
import com.wenqu.ai.vo.artifact.ArtifactMoveBatchVo;
import com.wenqu.ai.vo.artifact.ArtifactRowVo;
import com.wenqu.ai.vo.artifact.ArtifactSignVo;
import com.wenqu.ai.vo.artifact.ArtifactStatsVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.util.List;

/**
 * 产物接口（我的产物）：模型在回答中生成的可下载文件。
 * <p>
 * 本类只做 HTTP 路由、DTO 绑定与 ZIP 文件流适配；业务编排在 service.artifactapi 下服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/artifact")
@RequiredArgsConstructor
@Tag(name = "产物", description = "模型生成的产物文件（我的产物）")
public class ArtifactController {

    private final ArtifactWebService webService;

    @Operation(summary = "我的产物列表",
            description = "当前用户生成的产物；keyword 匹配文件名/显示名/说明，url 为可直接下载的签名地址。"
                    + "可选 projectId（__unassigned__=没挂工作区的存量产物）、kind（page/doc/sheet/image/code/archive/other）、"
                    + "timeRange（7d/30d/90d/mtd）、expiring（只看 7 天内清理）、"
                    + "sort（time_desc/time_asc/size_desc/size_asc/name_asc）")
    @Permission("artifact:read")
    @GetMapping("/list")
    public ResultJson<List<ArtifactRowVo>> list(@RequestParam(value = "keyword", required = false) String keyword,
                           @RequestParam(value = "projectId", required = false) String projectId,
                           @RequestParam(value = "kind", required = false) String kind,
                           @RequestParam(value = "timeRange", required = false) String timeRange,
                           @RequestParam(value = "expiring", required = false) Boolean expiring,
                           @RequestParam(value = "sort", required = false) String sort) {
        return webService.list(keyword, projectId, kind, timeRange, expiring, sort);
    }

    @Operation(summary = "我的产物概览", description = "全局口径：数量、占用空间、7/30 天内清理、本月新增、各类型数量")
    @Permission("artifact:read")
    @GetMapping("/stats")
    public ResultJson<ArtifactStatsVo> stats() {
        return webService.stats();
    }

    @Operation(summary = "移动产物到其他工作区",
            description = "body: {projectId}；传空串或 __none__ = 摘掉归属（退回「会话」一档）。"
                    + "归档区可作为目标；移动不碰文件本身")
    @Permission("artifact:write")
    @PutMapping("/{id}/project")
    public ResultJson<Void> moveProject(@PathVariable("id") String id,
                                  @RequestBody(required = false) ArtifactProjectRequest body) {
        return webService.moveProject(id, body);
    }

    @Operation(summary = "重命名产物显示名",
            description = "只改 display_name（不含扩展名），不改文件名/存储路径/下载地址；"
                    + "body: {displayName}，空白 = 恢复原文件名")
    @Permission("artifact:write")
    @PutMapping("/{id}/name")
    public ResultJson<ArtifactRowVo> rename(@PathVariable("id") String id,
                             @RequestBody(required = false) ArtifactRenameRequest body) {
        return webService.rename(id, body);
    }

    @Operation(summary = "批量移动产物到工作区",
            description = "body: {ids, projectId}；projectId 空串/__none__ = 摘掉归属。逐条校验归属，"
                    + "返回 {moved, skipped}，skipped 为不存在/已删除/无权的 id")
    @Permission("artifact:write")
    @PutMapping("/project-batch")
    public ResultJson<ArtifactMoveBatchVo> moveProjectBatch(@RequestBody(required = false) ArtifactBatchRequest req) {
        return webService.moveProjectBatch(req);
    }

    /**
     * 批量下载：先校验后开流。成功时回 application/zip，失败（没选中/超限/全部不可取）回 400 JSON。
     * <p>用 {@link StreamingResponseBody} 逐条写盘，不把整包读进内存。
     */
    @Operation(summary = "批量下载产物", description = "body: {ids}；单次 ≤50 个 / ≤100MB。"
            + "成功回 application/zip，同名条目自动加序号；取不回的单条静默跳过")
    @Permission("artifact:read")
    @PostMapping("/batch-download")
    public ResponseEntity<?> batchDownload(@RequestBody(required = false) ArtifactBatchRequest req) {
        ArtifactWebService.ZipDownload download;
        try {
            download = webService.prepareZipDownload(req);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ResultJson.error(e.getMessage()));
        }
        StreamingResponseBody body = out -> webService.writeZip(download.plan(), out);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, "application/zip")
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + download.filename() + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(body);
    }

    @Operation(summary = "删除产物", description = "删除自己的产物（同时删除文件）；删他人的返回 403")
    @Permission("artifact:delete")
    @DeleteMapping("/{id}")
    public ResultJson<Void> delete(@PathVariable("id") String id) {
        return webService.delete(id);
    }

    /**
     * 按产物 id 批量换发新鲜签名地址（对话页下载用）。
     * <p>入参是id 而非 url：避免开放「给任意路径签名」的能力（那会把产物鉴权降级成万能签名器，
     * 可签出他人产物与文档截图）。归属逐条校验，取不回的静默跳过，前端无需处理部分失败。
     */
    @Operation(summary = "换发产物签名", description = "按产物 id 返回带新鲜签名的下载地址（签名 1 小时过期，"
            + "对话页长时间停留后需换发）；取不回的（不存在/已删/无权/文件已清理）直接跳过")
    @Permission("artifact:write")
    @PostMapping("/refresh-sign")
    public ResultJson<List<ArtifactSignVo>> refreshSign(@RequestBody ArtifactBatchRequest req) {
        return webService.refreshSign(req);
    }

    /**
     * 读一份产物的文本原文（预览台里「读字」那一档：Markdown / 代码 / 分隔符表）。
     * <p>入参是 id 而不是路径，与 {@link #refreshSign} 同一口径：给路径等于开放「读任意文件」。
     */
    @Operation(summary = "读产物文本原文", description = "按产物 id 取文本内容，只回前一段并带 truncated 标记；"
            + "非文本类型/无权/文件已清理回可读错误")
    @Permission("artifact:read")
    @GetMapping("/{id}/content")
    public ResultJson<ArtifactContentVo> content(@PathVariable("id") String id) {
        return webService.content(id);
    }

    @Operation(summary = "批量删除产物", description = "逐条删除（逐条校验归属，复用单条口径）；"
            + "返回 {deleted, skipped}，skipped 为不存在/已删除/无权的 id")
    @Permission("artifact:delete")
    @PostMapping("/batch-delete")
    public ResultJson<ArtifactDeleteBatchVo> deleteBatch(@RequestBody ArtifactBatchRequest req) {
        return webService.deleteBatch(req);
    }
}
