package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 市场列表查询参数（GET /market 的 query 参数对象：Spring 按名字绑定，HTTP 契约不变）。 */
@Data
@Schema(description = "市场列表查询参数")
public class MarketQuery {
    @Schema(description = "物品类型")
    private String type;
    @Schema(description = "关键词")
    private String keyword;
    @Schema(description = "标签")
    private String tag;
    @Schema(description = "true=只看我上架的（管理视图）")
    private boolean mine = false;
    @Schema(description = "排序：update_time=最新（默认）、install_count=最多安装")
    private String sort;
    @Schema(description = "页码（默认 1）")
    private int page = 1;
    @Schema(description = "每页条数（默认 24）")
    private int pageSize = 24;
}
