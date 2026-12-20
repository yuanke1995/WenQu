package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

/** 会话级模型覆盖与可用性提示。 */
@Schema(description = "会话级模型覆盖（空=跟随个人默认）与失效原因")
public record SessionModelVo(
        @Schema(description = "会话级模型覆盖（引用 providerId/modelId；空=跟随个人默认）") String model,
        @Schema(description = "该模型当前不可用的原因文案（可用或未设置时为空串）") String modelIssue) {
}
