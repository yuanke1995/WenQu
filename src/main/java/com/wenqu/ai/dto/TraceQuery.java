package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 执行记录列表查询参数（GET /trace/list 的 query 参数对象：Spring 按名字绑定，HTTP 契约不变）。
 */
@Data
@Schema(description = "执行记录列表查询参数")
public class TraceQuery {
    @Schema(description = "记录类型：chat（默认）/ workflow")
    private String kind = "chat";
    @Schema(description = "页码（从 1 起）")
    private int page = 1;
    @Schema(description = "每页条数（10~100）")
    private int size = 20;
    @Schema(description = "关键词（匹配问题文本）")
    private String keyword;
    @Schema(description = "有无引用（0/1）；工作流忽略")
    private Integer hasCitation;
    @Schema(description = "评分（1 赞 / 0 差评）；工作流忽略")
    private Integer rating;
    @Schema(description = "只看最近 N 天（0=不限）")
    private Integer days = 0;
    @Schema(description = "智能体 id")
    private String agentId;
}
