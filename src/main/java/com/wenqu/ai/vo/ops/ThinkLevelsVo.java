package com.wenqu.ai.vo.ops;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

/**
 * 个人按模型的思考档位。
 * <p>{@code levels} 的结构由思考偏好存储决定（模型引用 → 档位），故保持动态 Map。
 */
@Schema(description = "个人按模型的思考档位")
public record ThinkLevelsVo(
        @Schema(description = "模型引用 → 已选档位（未选的不在表中）") Map<String, String> levels) {
}
