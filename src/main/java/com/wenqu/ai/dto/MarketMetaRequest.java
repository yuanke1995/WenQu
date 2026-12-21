package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 市场物品展示信息修改请求。 */
@Data
@Schema(description = "编辑市场物品展示信息请求（不动内容与版本）")
public class MarketMetaRequest {
    @Schema(description = "一句话摘要（卡片副标题）")
    private Object summary;
    @Schema(description = "详细介绍（Markdown）")
    private Object description;
    @Schema(description = "标签清单")
    private Object tags;
}
