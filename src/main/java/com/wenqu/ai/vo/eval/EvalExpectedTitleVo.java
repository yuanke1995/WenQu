package com.wenqu.ai.vo.eval;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 用例期望命中项（知识块或文档；missing=已失效）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "用例期望命中项（知识块或文档）")
public record EvalExpectedTitleVo(
        @Schema(description = "知识块或文档 ID")
        String id,
        @Schema(description = "可读标题（查不到时显示「（已失效）」）")
        String title,
        @Schema(description = "是否为文档项（true=文档；知识块项不返回该键）")
        Boolean doc,
        @Schema(description = "是否已失效（库里查不到）")
        boolean missing) {
}
