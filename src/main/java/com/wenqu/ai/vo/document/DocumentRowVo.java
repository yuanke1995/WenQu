package com.wenqu.ai.vo.document;

import com.wenqu.ai.model.AiDocument;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 文档列表行（与实体序列化逐键一致）。 */
@Schema(description = "文档行：解析状态、分块数与归属知识库")
public record DocumentRowVo(
        @Schema(description = "文档 ID") String id,
        @Schema(description = "归属租户 ID") String tenantId,
        @Schema(description = "原始文件名") String fileName,
        @Schema(description = "文件类型（扩展名小写；网页导入为 url）") String fileType,
        @Schema(description = "已切分的知识块数") Integer chunkCount,
        @Schema(description = "解析状态：0=生效 1=已弃用 2=解析中 3=解析失败 4=已删除") Integer status,
        @Schema(description = "解析失败原因（成功时为空）") String failReason,
        @Schema(description = "解析进度百分比（0~100；非解析中时为 0）") Integer parseProgress,
        @Schema(description = "解析阶段文案（如「正在切分」）") String parseDesc,
        @Schema(description = "文件字节数") Long fileSize,
        @Schema(description = "文档描述（上传时填写，可空）") String description,
        @Schema(description = "网页导入的源地址（普通上传为空）") String sourceUrl,
        @Schema(description = "网页快照的内容哈希（重复导入判重用）") String sourceHash,
        @Schema(description = "文件内容 SHA-256（增量重解析判重用）") String contentSha256,
        @Schema(description = "所属知识库 ID（空=默认知识库）") String kbId,
        @Schema(description = "文档级视觉模型覆盖（空=跟随知识库）") String visionRef,
        @Schema(description = "文档标签（逗号分隔）") String tags,
        @Schema(description = "是否在回收站：0=否 1=是") Integer deleted,
        @Schema(description = "进入回收站的时刻（未删除为空）") LocalDateTime deletedAt,
        @Schema(description = "版本号（同名文件重传时递增）") Integer version,
        @Schema(description = "上传人 uid") String createdBy,
        @Schema(description = "创建时间") LocalDateTime createTime,
        @Schema(description = "更新时间") LocalDateTime updateTime,
        @Schema(description = "自动刷新开关：0=关 1=开") Integer autoRefresh,
        @Schema(description = "自动刷新的定时规则（5 段 cron；未开启为空）") String refreshCron,
        @Schema(description = "最近一次自动刷新时刻") LocalDateTime lastRefreshAt,
        @Schema(description = "下次自动刷新时刻") LocalDateTime nextRefreshAt) {

    public static DocumentRowVo from(AiDocument d) {
        if (d == null){ return null; }
        return new DocumentRowVo(d.getId(), d.getTenantId(), d.getFileName(), d.getFileType(),
                d.getChunkCount(), d.getStatus(), d.getFailReason(), d.getParseProgress(), d.getParseDesc(),
                d.getFileSize(), d.getDescription(), d.getSourceUrl(), d.getSourceHash(), d.getContentSha256(),
                d.getKbId(), d.getVisionRef(), d.getTags(), d.getDeleted(), d.getDeletedAt(), d.getVersion(),
                d.getCreatedBy(), d.getCreateTime(), d.getUpdateTime(), d.getAutoRefresh(), d.getRefreshCron(),
                d.getLastRefreshAt(), d.getNextRefreshAt());
    }
}
