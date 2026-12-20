package com.wenqu.ai.vo.workflow;

import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** DSL 校验 + 编译 dry-run 结果（结构错误逐条、是否编译通过、节点/边数量）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "DSL 校验 + 编译 dry-run 结果")
public record WorkflowValidateVo(
        @Schema(description = "结构校验问题（逐条可定位；空数组=通过）")
        List<String> errors,
        @Schema(description = "翻译层是否编译通过（结构合法但编不出来时 false）")
        boolean compiled,
        @Schema(description = "节点数（解析失败时不返回）")
        Integer nodeCount,
        @Schema(description = "边数（解析失败时不返回）")
        Integer edgeCount,
        @Schema(description = "编译失败原因（未开放类型/库层拒绝；编译通过时不返回）")
        String compileError) {
}
