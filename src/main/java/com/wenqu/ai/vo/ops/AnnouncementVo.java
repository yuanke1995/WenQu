package com.wenqu.ai.vo.ops;

import io.swagger.v3.oas.annotations.media.Schema;
import com.wenqu.ai.model.Announcement;

import java.time.LocalDateTime;

/** 平台公告视图（管理清单、发布返回与成员横幅共用；字段与 Announcement 对外序列化一致）。 */
@Schema(description = "平台公告（管理清单、发布返回与成员横幅共用）")
public record AnnouncementVo(
        @Schema(description = "公告 ID")
        String id,
        @Schema(description = "归属租户 ID")
        String tenantId,
        @Schema(description = "标题（横幅主文本）")
        String title,
        @Schema(description = "正文")
        String content,
        @Schema(description = "正文格式：plain=纯文本 markdown=Markdown")
        String contentFormat,
        @Schema(description = "级别：info=通知 warn=警示 danger=紧急")
        String level,
        @Schema(description = "展示对象：all=全员 department=指定部门 role=指定角色")
        String audienceType,
        @Schema(description = "展示对象 ID 清单（部门 ID / 角色 code，逗号分隔；全员为空）")
        String audienceIds,
        @Schema(description = "生效开始（空=发布时间起）")
        LocalDateTime startTime,
        @Schema(description = "生效结束（空=直到手动下线）")
        LocalDateTime endTime,
        @Schema(description = "发布状态：1=发布中 0=已下线")
        Integer enabled,
        @Schema(description = "发布人 uid")
        String createdBy,
        @Schema(description = "创建时间")
        LocalDateTime createTime,
        @Schema(description = "更新时间")
        LocalDateTime updateTime,
        @Schema(description = "已读人数（仅管理清单填充）")
        Long readCount,
        @Schema(description = "受众总数（已读进度条分母；仅管理清单填充）")
        Long audienceCount,
        @Schema(description = "当前用户是否已读（仅成员横幅填充）")
        Boolean read) {

    /** 从实体映射为响应 VO（不改实体语义）。 */
    public static AnnouncementVo from(Announcement a) {
        if (a == null){ return null; }
        return new AnnouncementVo(
                a.getId(),
                a.getTenantId(),
                a.getTitle(),
                a.getContent(),
                a.getContentFormat(),
                a.getLevel(),
                a.getAudienceType(),
                a.getAudienceIds(),
                a.getStartTime(),
                a.getEndTime(),
                a.getEnabled(),
                a.getCreatedBy(),
                a.getCreateTime(),
                a.getUpdateTime(),
                a.getReadCount(),
                a.getAudienceCount(),
                a.getRead());
    }
}
