package com.wenqu.ai.vo.tenant;

import java.time.LocalDateTime;

/** 开通申请进度公开视图（按编号 + 邮箱查询）。 */
public record TenantRequestStatusVo(
        String id,
        String orgName,
        String desiredId,
        String status,
        String statusLabel,
        String reviewNote,
        String openedTenant,
        LocalDateTime createTime,
        LocalDateTime reviewedAt,
        LocalDateTime deliveredAt) {
}
