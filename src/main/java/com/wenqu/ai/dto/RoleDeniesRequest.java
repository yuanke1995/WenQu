package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 角色 deny 规则保存请求。 */
@Schema(description = "角色显式拒绝清单请求")
@Data
public class RoleDeniesRequest  {
    @Schema(description = "显式拒绝的授权点清单（全量替换）")
    private Object denies;
}
