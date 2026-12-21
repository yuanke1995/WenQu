package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 审计事件查询参数（GET /audit 的 query 参数对象：Spring 按名字绑定，HTTP 契约不变）。
 */
@Data
@Schema(description = "审计事件查询参数")
public class AuditQuery {
    @Schema(description = "只看最近 N 天（默认 7）")
    private int days = 7;
    @Schema(description = "操作人 uid 过滤")
    private String actor;
    @Schema(description = "目标对象过滤")
    private String target;
    @Schema(description = "动作名过滤")
    private String action;
    @Schema(description = "关键词（模糊匹配详情）")
    private String keyword;
    @Schema(description = "页码（从 1 起）")
    private int page = 1;
    @Schema(description = "每页条数（默认 50）")
    private int size = 50;
    @Schema(description = "租户 id（平台级管理员跨租户查询用；空=按当前租户）")
    private String tenant;
}
