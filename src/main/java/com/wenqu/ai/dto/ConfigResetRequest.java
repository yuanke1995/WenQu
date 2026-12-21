package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 恢复分组默认值请求。 */
@Schema(description = "重置配置请求")
@Data
public class ConfigResetRequest  {
    @Schema(description = "要重置的配置键清单（空=全部）")
    private Object groups;
}
