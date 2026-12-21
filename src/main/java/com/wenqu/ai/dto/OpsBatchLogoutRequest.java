package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 批量强制下线请求。 */
@Schema(description = "批量强制下线请求")
@Data
public class OpsBatchLogoutRequest  {
    @Schema(description = "要下线的账号清单（单次上限 100 个）")
    private Object uids;
}
