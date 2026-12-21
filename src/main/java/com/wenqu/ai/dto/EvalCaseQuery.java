package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 评测用例列表查询参数（GET /eval/cases 的 query 参数对象：Spring 按名字绑定，HTTP 契约不变）。 */
@Data
@Schema(description = "评测用例列表查询参数")
public class EvalCaseQuery {
    @Schema(description = "评测集 id")
    private String setId;
    @Schema(description = "库范围 id")
    private String scopeKbId;
    @Schema(description = "过滤条件")
    private String filter;
    @Schema(description = "关键词")
    private String keyword;
    @Schema(description = "页码（从 1 起）")
    private int page = 1;
    @Schema(description = "每页条数（默认 20）")
    private int size = 20;
}
