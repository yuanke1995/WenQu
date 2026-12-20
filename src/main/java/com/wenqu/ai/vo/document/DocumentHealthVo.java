package com.wenqu.ai.vo.document;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 文档健康度报告。 */
@Schema(description = "文档健康度报告")
public record DocumentHealthVo(
        @Schema(description = "逐库健康行（按块总数倒序）") List<DocumentHealthRowVo> kbs,
        @Schema(description = "全局关键词索引漂移信号") DocumentHealthIndexVo index) {
}
