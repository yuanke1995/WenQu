package com.wenqu.ai.vo.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 单项配置的来源追踪。
 * <p>其余字段空值同样带键；{@code userOverride} 只在请求带 uid 时出现，故只有它按非空下发。
 */
@Schema(description = "单项配置的来源追踪")
public record ConfigItemVo(
        @Schema(description = "配置键（完整键名，含分组前缀）") String key,
        @Schema(description = "生效值（敏感项已掩码）") String value,
        @Schema(description = "生效层枚举名") String layer,
        @Schema(description = "生效层的中文说明") String layerText,
        @Schema(description = "字段类型（switch/number/select/text 等）") String type,
        @Schema(description = "出厂默认值（敏感项已掩码）") String seed,
        @Schema(description = "库里是否有这一行") boolean hasRow,
        @Schema(description = "该键是否在 schema 里登记为可编辑") boolean defined,
        @Schema(description = "存值校验错误（合法为 null）") String invalid,
        @Schema(description = "指定成员的个人覆盖值（敏感项已掩码；请求带 uid 时返回）")
        @JsonInclude(JsonInclude.Include.NON_NULL) String userOverride) {
}
