package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 审计事件查询参数（MyBatis 单对象参数：字段名与 SQL 的 #{xxx} 绑定名一一对应）。
 */
@Data
@Schema(description = "审计事件查询参数")
public class AuditEventQuery {
    @Schema(description = "起始时间")
    private LocalDateTime from;
    @Schema(description = "结束时间")
    private LocalDateTime to;
    @Schema(description = "操作人 uid")
    private String actor;
    @Schema(description = "被操作对象")
    private String target;
    @Schema(description = "动作名")
    private String action;
    @Schema(description = "关键词")
    private String keyword;
    @Schema(description = "租户 id")
    private String tenantId;
    @Schema(description = "偏移量")
    private int offset;
    @Schema(description = "条数上限")
    private int limit;
}
