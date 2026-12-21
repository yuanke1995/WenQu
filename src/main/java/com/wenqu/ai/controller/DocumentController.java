package com.wenqu.ai.controller;

import com.wenqu.ai.dto.DocumentBatchReparseRequest;
import com.wenqu.ai.dto.DocumentBatchStatusRequest;
import com.wenqu.ai.dto.DocumentIdsRequest;
import com.wenqu.ai.dto.DocumentRollbackRequest;
import com.wenqu.ai.dto.DocumentStatusRequest;
import com.wenqu.ai.dto.DocumentUploadRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.document.DocumentAdminService;
import com.wenqu.ai.service.document.DocumentBatchService;
import com.wenqu.ai.service.document.DocumentCommandService;
import com.wenqu.ai.service.document.DocumentQueryService;
import com.wenqu.ai.vo.document.DocumentHealthVo;
import com.wenqu.ai.vo.document.DocumentRowVo;
import com.wenqu.ai.vo.document.DocumentVersionVo;
import com.wenqu.ai.vo.document.ParseDeadTaskVo;
import com.wenqu.ai.vo.document.ParseQueueStatsVo;
import com.wenqu.ai.vo.document.RecycleBatchItemVo;
import com.wenqu.ai.service.document.DocumentUploadService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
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

import java.util.List;
import java.util.Map;
import org.springframework.web.multipart.MultipartFile;

/**
 * 文档管理控制器：支持单/批量上传（异步解析）、列表、删除、启停用、重解析与批量操作。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；上传/查询/命令/批量/运维编排在 service.document 下五个服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/document")
@RequiredArgsConstructor
@Tag(name = "文档管理", description = "文档上传/解析、列表、启停用、重解析、批量操作、命中统计")
public class DocumentController {

    private final DocumentUploadService uploadService;
    private final DocumentQueryService queryService;
    private final DocumentCommandService commandService;
    private final DocumentBatchService batchService;
    private final DocumentAdminService adminService;

    @Operation(summary = "上传文档", description = "上传单个文档（docx/pdf/xlsx/ppt/pptx/txt/md/csv），"
                    + "异步解析，返回文档 ID 和解析状态；按用户限频（ratelimit.uploadPerMinute）。visionRef"
                            + " 可选：文档级视觉模型覆盖（引用 {providerId}/{modelId}），对该文档所有图片理解生效；空=跟随知识库")
    @Permission("document:write")
    @PostMapping("/upload")
    public ResultJson<DocumentRowVo> upload(
            @Parameter(description = "文档文件")
            @RequestParam("file") MultipartFile file,
            @Parameter(description = "文档描述（可选）")
            @RequestParam(value = "description", required = false) String description,
            @Parameter(description = "目标知识库（可选；空=默认知识库）")
            @RequestParam(value = "kbId", required = false) String kbId,
            @Parameter(description = "文档级视觉模型覆盖（可选；空=跟随知识库）")
            @RequestParam(value = "visionRef", required = false) String visionRef,
            @Parameter(description = "同名新版本确认覆盖")
            @RequestParam(value = "force", required = false, defaultValue = "false") boolean force,
            HttpServletRequest httpRequest) throws Exception {
        return uploadService.upload(file, new DocumentUploadRequest(description, kbId, visionRef, force), httpRequest);
    }

    @Operation(summary = "网页 URL 导入", description = "抓取网页 HTML 快照入库（file_type=url），异步走与上传相同的解析/向量化链路；"
            + "仅支持 http/https 公网地址，重定向逐跳校验（防内网探测）；同名页面重复导入按替换语义走增量重解析")
    @Permission("document:write")
    @PostMapping("/import-url")
    public ResultJson<DocumentRowVo> importUrl(
            @Parameter(description = "网页 URL")
            @RequestParam("url") String url,
            @Parameter(description = "文档描述（可选）")
            @RequestParam(value = "description", required = false) String description,
            @Parameter(description = "目标知识库（可选；空=默认知识库）")
            @RequestParam(value = "kbId", required = false) String kbId,
            HttpServletRequest httpRequest) throws Exception {
        return uploadService.importUrl(url, new DocumentUploadRequest(description, kbId, null, false), httpRequest);
    }

    @Operation(summary = "批量上传文档", description = "批量上传多个文档，逐个提交异步解析，返回每个文件的上传结果；"
            + "按用户限频（ratelimit.uploadPerMinute）。visionRef 可选：文档级视觉模型覆盖（应用到所有文件；空=跟随知识库）")
    @Permission("document:write")
    @PostMapping("/upload/batch")
    public ResultJson<List<RecycleBatchItemVo>> uploadBatch(
            @Parameter(description = "文档文件列表")
            @RequestParam("file") MultipartFile[] files,
            @Parameter(description = "批量描述（可选，应用到所有文件）")
            @RequestParam(value = "description", required = false) String description,
            @Parameter(description = "目标知识库（可选；空=默认知识库）")
            @RequestParam(value = "kbId", required = false) String kbId,
            @Parameter(description = "文档级视觉模型覆盖（可选，应用到所有文件；"
                    + "空=跟随知识库）") @RequestParam(value = "visionRef", required = false) String visionRef,
            @Parameter(description = "同名新版本确认覆盖")
            @RequestParam(value = "force", required = false, defaultValue = "false") boolean force,
            HttpServletRequest httpRequest) {
        return uploadService.uploadBatch(files, new DocumentUploadRequest(description, kbId, visionRef, force),
                httpRequest);
    }

    @Operation(summary = "解析队列状态", description = "当前解析队列的排队数/执行数/终态数（前端展示「排队 N / 执行 M」，并对齐轮询）；"
            + "kbId 传知识库 ID 时只统计该库的任务（文档管理页页头用，默认库含 kb_id 为空的历史任务），不传=全平台")
    @Permission("document:read")
    @GetMapping("/queue/stats")
    public ResultJson<ParseQueueStatsVo> queueStats(@Parameter(description = "知识库 ID（可选）") @RequestParam(value = "kbId",
        required = false) String kbId) {
        return queryService.queueStats(kbId);
    }

    @Operation(summary = "作废（终态失败）解析任务清单", description = "文档管理页「作废」胶囊下钻：列出已终态失败（status=4）的解析任务，"
            + "含文档名（文档已删则为 null）、失败原因、完成时间；kbId 不传=全平台，传则只列该库（默认库并上 kb_id 为空的历史任务）")
    @Permission("document:read")
    @GetMapping("/queue/dead")
    public ResultJson<List<ParseDeadTaskVo>> deadTasks(
            @Parameter(description = "知识库 ID（可选）")
            @RequestParam(value = "kbId", required = false) String kbId) {
        return queryService.deadTasks(kbId);
    }

    @Operation(summary = "删除一条解析任务", description = "清理已无意义的作废/孤儿解析任务行（如源文件缺失、文档已入库却残留的过期失败记录）。"
            + "仅删任务行，不碰文档内容与向量；文档还在时仍优先用「重解析」。仅能删终态失败（status=4）的任务")
    @Permission("document:write")
    @DeleteMapping("/queue/task/{taskId}")
    public ResultJson<Integer> deleteTask(
            @Parameter(description = "解析任务 ID")
            @PathVariable("taskId") String taskId) {
        return commandService.deleteTask(taskId);
    }

    @Operation(summary = "文档列表", description = "获取文档列表（含解析状态、分块数、文件大小等）；"
            + "kbId 传知识库 ID 时只返回该库文档（默认库含 kb_id 为空的历史文档），不传返回全部；"
            + "普通用户仅返回自己创建的、默认库及其中文档")
    @Permission("document:read")
    @GetMapping("/list")
    public ResultJson<List<DocumentRowVo>> list(@Parameter(description = "知识库 ID（可选）") @RequestParam(value = "kbId",
        required = false) String kbId) {
        return ResultJson.ok(queryService.list(kbId).stream().map(DocumentRowVo::from).toList());
    }

    @Operation(summary = "下载源文件", description = "取回上传的原始文件（个人文件区：备份/本地查看用）")
    @Permission("document:read")
    @GetMapping("/{id}/source")
    public ResponseEntity<Resource> downloadSource(
            @Parameter(description = "文档 ID")
            @PathVariable("id") String id) {
        return queryService.downloadSource(id);
    }

    @Operation(summary = "删除文档", description = "进入回收站（软删保留内容，可恢复）；解析中的文档直接彻底删除。回收站见 GET /document/recycle")
    @Permission("document:delete")
    @DeleteMapping("/{id}")
    public ResultJson<String> delete(
            @Parameter(description = "文档 ID")
            @PathVariable("id") String id,
            HttpServletRequest httpRequest) {
        return commandService.delete(id);
    }

    @Operation(summary = "回收站列表", description = "软删文档（内容保留可恢复）；kbId 过滤时默认库并入 kb_id 为空的历史行，最近 500 条；"
            + "管理员全量，普通用户仅自己上传的行（官方内置库的旧篇目CreatedBy=system，无人可管，天然不可见）")
    @Permission("document:restore")
    @GetMapping("/recycle")
    public ResultJson<List<DocumentRowVo>> recycle(@Parameter(description = "知识库 ID（空=全部）")
                              @RequestParam(value = "kbId", required = false) String kbId) {
        return ResultJson.ok(queryService.recycle(kbId).stream().map(DocumentRowVo::from).toList());
    }

    @Operation(summary = "从回收站恢复", description = "同名生效文档冲突或所属知识库已删除时拒绝；向量未动，恢复即检索可用")
    @Permission("document:restore")
    @PostMapping("/{id}/restore")
    public ResultJson<String> restore(@Parameter(description = "文档 ID") @PathVariable("id") String id) {
        return commandService.restore(id);
    }

    @Operation(summary = "彻底删除", description = "物理清除向量/知识块/源文件/图片/版本快照，不可恢复（回收站行专用）")
    @Permission("document:delete")
    @PostMapping("/{id}/purge")
    public ResultJson<String> purgeDoc(@Parameter(description = "文档 ID") @PathVariable("id") String id) {
        return commandService.purgeDoc(id);
    }

    @Operation(summary = "清空回收站", description = "逐条彻底删除该库回收站的文档；无管理权限的文档跳过并计数")
    @Permission("document:delete")
    @PostMapping("/recycle/purge")
    public ResultJson<String> purgeRecycle(@Parameter(description = "知识库 ID") @RequestParam("kbId") String kbId) {
        return batchService.purgeRecycle(kbId);
    }

    @Operation(summary = "批量恢复", description = "从回收站批量恢复（{ids:[...]}）；逐个校验管理权与同名/所属库冲突，失败项跳过并回传原因")
    @Permission("document:restore")
    @PostMapping("/recycle/batch/restore")
    public ResultJson<List<RecycleBatchItemVo>> batchRestore(
            @Parameter(description = "{\"ids\": [\"docId1\", \"docId2\"]}") @RequestBody DocumentIdsRequest body) {
        return batchService.batchRestore(body);
    }

    @Operation(summary = "批量彻底删除", description = "批量物理清除回收站文档（{ids:[...]}）；仅接受回收站行，生效文档不会被本接口删除")
    @Permission("document:delete")
    @PostMapping("/recycle/batch/purge")
    public ResultJson<List<RecycleBatchItemVo>> batchPurge(
            @Parameter(description = "{\"ids\": [\"docId1\", \"docId2\"]}") @RequestBody DocumentIdsRequest body) {
        return batchService.batchPurge(body);
    }

    @Operation(summary = "启停用文档", description = "设置文档状态：0=生效（参与检索），1=弃用（不参与检索）")
    @Permission("document:write")
    @PutMapping("/{id}/status")
    public ResultJson<String> updateStatus(
            @Parameter(description = "文档 ID")
            @PathVariable("id") String id,
            @Valid @RequestBody DocumentStatusRequest body) {
        return commandService.updateStatus(id, body);
    }

    @Operation(summary = "重解析文档", description = "复用源文件重新解析+向量化，适用于文档内容更新后重新入库")
    @Permission("document:write")
    @PostMapping("/{id}/reparse")
    public ResultJson<String> reparse(
            @Parameter(description = "文档 ID")
            @PathVariable("id") String id) {
        return commandService.reparse(id);
    }

    @Operation(summary = "设置网页源自动刷新", description = "为 file_type=url 的文档配置自动刷新开关与 cron（5段，如 0 3 * * *）；" +
            "开启后由调度中心按 cron 重新抓网重建，关闭则清空下次刷新时刻")
    @Permission("document:write")
    @PutMapping("/{id}/refresh-config")
    public ResultJson<String> refreshConfig(
            @Parameter(description = "文档 ID")
            @PathVariable("id") String id,
            @Parameter(description = "autoRefresh: 0/1")
            @RequestParam("autoRefresh") int autoRefresh,
            @Parameter(description = "refreshCron（5段，开启时必填）")
            @RequestParam(value = "refreshCron", required = false) String refreshCron) {
        return commandService.refreshConfig(id, autoRefresh, refreshCron);
    }

    @Operation(summary = "补齐图片描述", description = "对解析时未描述成功的图片后台补描述并回写知识块（重新向量化+索引同步）")
    @Permission("document:write")
    @PostMapping("/{id}/backfill-descriptions")
    public ResultJson<String> backfillDescriptions(
            @Parameter(description = "文档 ID")
            @PathVariable("id") String id) {
        return commandService.backfillDescriptions(id);
    }

    @Operation(summary = "设置文档标签", description = "tags：逗号分隔（如 部门A,合同,2026），空串=清空；"
            + "规范化去重后落库。供智能体检索标签收窄（knowledgeTags）与文档筛选用，late-binding 即时生效无需重建索引")
    @Permission("document:write")
    @PutMapping("/{id}/tags")
    public ResultJson<String> setTags(
            @Parameter(description = "文档 ID")
            @PathVariable("id") String id,
            @Parameter(description = "逗号分隔标签，空串=清空")
            @RequestParam("tags") String tags) {
        return commandService.setTags(id, tags);
    }

    @Operation(summary = "批量删除文档", description = "批量删除多个文档（进入回收站，可恢复）；解析中的文档直接彻底删除")
    @Permission("document:delete")
    @PostMapping("/batch/delete")
    public ResultJson<String> batchDelete(
            @Parameter(description = "{\"ids\": [\"docId1\", \"docId2\"]}")
            @RequestBody DocumentIdsRequest body,
            HttpServletRequest httpRequest) {
        return batchService.batchDelete(body);
    }

    @Operation(summary = "批量重解析", description = "批量复用源文件重新解析+向量化，逐个返回结果（解析中的文档跳过并提示）")
    @Permission("document:write")
    @PostMapping("/batch/reparse")
    public ResultJson<List<RecycleBatchItemVo>> batchReparse(
            @Parameter(description = "{\"ids\": [\"docId1\"], \"kbId\": \"可选，按库筛选表格文档\"}")
            @RequestBody DocumentBatchReparseRequest body,
            HttpServletRequest httpRequest) {
        return batchService.batchReparse(body);
    }

    @Operation(summary = "批量启停用", description = "批量设置多个文档的启用/弃用状态")
    @Permission("document:write")
    @PostMapping("/batch/status")
    public ResultJson<String> batchStatus(
            @Parameter(description = "{\"ids\": [\"docId1\"], \"status\": 0|1}")
            @RequestBody DocumentBatchStatusRequest body) {
        return batchService.batchStatus(body);
    }

    @Operation(summary = "文档命中统计", description = "从问答日志聚合各文档的命中次数（跨资源视图，仅管理员）")
    @Permission("document:admin")
    @GetMapping("/stats")
    public ResultJson<Map<String, Long>> stats() {
        return adminService.stats();
    }

    @Operation(summary = "知识库健康度", description = "按库聚合：文档态分布（生效/弃用/解析中/失败）、块规模与未向量化数，"
            + "附全局关键词索引漂移信号（indexedCount vs 有效块数）。只读聚合，不触发对账/修复。仅管理员")
    @Permission("document:admin")
    @GetMapping("/health")
    public ResultJson<DocumentHealthVo> health() {
        return adminService.health();
    }

    @Operation(summary = "向量索引诊断", description = "诊断某知识库向量索引：ACL 可过滤字段是否就绪、存量向量是否已带 ACL 标签"
            + "（两者含义不同——字段齐备≠标签已回填，FT.ALTER 只改 schema 不动历史 JSON）。仅管理员")
    @Permission("document:admin")
    @GetMapping("/vector-diagnose")
    public ResultJson<Map<String, Object>> vectorDiagnose(
            @Parameter(description = "知识库 ID")
            @RequestParam("kbId") String kbId) {
        return adminService.vectorDiagnose(kbId);
    }

    @Operation(summary = "同模型重建库向量", description = "不换向量模型，DROP 该库索引后按当前绑定重新向量化写回（异步）。"
            + "用途：存量向量补 ACL 标签（让检索期过滤下推生效）、修复被动过的索引 schema。仅管理员")
    @Permission("document:admin")
    @PostMapping("/rebuild-kb")
    public ResultJson<String> rebuildKb(
            @Parameter(description = "知识库 ID")
            @RequestParam("kbId") String kbId) {
        return adminService.rebuildKb(kbId);
    }

    @Operation(summary = "文档版本列表", description = "获取文档的历史版本列表（倒序）；共享范围内可见")
    @Permission("document:read")
    @GetMapping("/{id}/versions")
    public ResultJson<List<DocumentVersionVo>> versions(
            @Parameter(description = "文档 ID")
            @PathVariable("id") String id) {
        return queryService.versions(id);
    }

    @Operation(summary = "回滚文档版本", description = "回滚到指定版本：重建该版本的知识块与向量（历史引用仍可溯源）")
    @Permission("document:admin")
    @PostMapping("/{id}/rollback")
    public ResultJson<String> rollback(
            @Parameter(description = "文档 ID")
            @PathVariable("id") String id,
            @Parameter(description = "{\"version\": 2}")
            @Valid @RequestBody DocumentRollbackRequest body,
            HttpServletRequest httpRequest) {
        return commandService.rollback(id, body);
    }
}
