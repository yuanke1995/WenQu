package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 市场上架/下架请求。 */
@Schema(description = "市场物品上下架请求")
@Data
public class MarketStatusRequest  {
    @Schema(description = "是否上架：true=上架 false=下架")
    private Object online;
}
