package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 失败样本回归预览/执行结果。 */
@Schema(description = "失败样本回归预览/执行结果")
public record EvalRegressionVo(
        @Schema(description = "来源运行 ID")
        String runId,
        @Schema(description = "参数组名")
        String group,
        @Schema(description = "作用域知识库")
        String scopeKbId,
        @Schema(description = "目标回归集 ID")
        String setId,
        @Schema(description = "目标回归集版本号")
        Integer setVersion,
        @Schema(description = "失败样本条数")
        int failureCount,
        @Schema(description = "新建用例数")
        int created,
        @Schema(description = "本次打标数")
        int tagged,
        @Schema(description = "已有回归标数")
        int alreadyTagged,
        @Schema(description = "不可处理数")
        int blocked,
        @Schema(description = "是否因超过单次上限而截断")
        boolean truncated,
        @Schema(description = "逐条处理结果")
        List<EvalRegressionItemVo> items) {
}
