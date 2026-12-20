package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonInclude;

/** 用例写入结果：新增/更新/删除/导入/差评回流共用（按分支省略无关键）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "用例写入结果（新增/更新/删除/导入/差评回流共用，按分支省略无关键）")
public record EvalCaseMutationVo(
        @Schema(description = "是否更新成功（仅更新分支返回）")
        Boolean updated,
        @Schema(description = "是否删除成功（仅删除分支返回）")
        Boolean deleted,
        @Schema(description = "是否新增成功（新增/导入/回流分支返回）")
        Boolean added,
        @Schema(description = "未新增的原因（如「评估集已存在相同问题」）")
        String reason,
        @Schema(description = "用例 ID（新增/回流分支返回）")
        String caseId,
        @Schema(description = "期望块数量（回流分支返回）")
        Integer expected,
        @Schema(description = "因同问题跳过导入的条数（导入分支返回）")
        Integer skipped) {
}
