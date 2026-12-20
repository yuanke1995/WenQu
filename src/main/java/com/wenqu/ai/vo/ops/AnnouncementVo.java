package com.wenqu.ai.vo.ops;

import com.wenqu.ai.model.Announcement;

import java.time.LocalDateTime;

/** 平台公告视图（管理清单、发布返回与成员横幅共用；字段与 Announcement 对外序列化一致）。 */
public record AnnouncementVo(
        String id,
        String tenantId,
        String title,
        String content,
        String contentFormat,
        String level,
        String audienceType,
        String audienceIds,
        LocalDateTime startTime,
        LocalDateTime endTime,
        Integer enabled,
        String createdBy,
        LocalDateTime createTime,
        LocalDateTime updateTime,
        Long readCount,
        Long audienceCount,
        Boolean read) {

    /** 从实体映射为响应 VO（不改实体语义）。 */
    public static AnnouncementVo from(Announcement a) {
        if (a == null) return null;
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
