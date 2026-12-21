package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 市场物品安装请求。 */
@Schema(description = "市场物品安装请求")
@Data
public class MarketInstallRequest  {
    @Schema(description = "同名是否覆盖")
    private Object overwrite;
}
