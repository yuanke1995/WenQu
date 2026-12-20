package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 用例分页视图（无评估集时 set/counts 为空形态）。 */
@Schema(description = "用例分页视图（无评估集时 set 为 null、counts 为空对象）")
public record EvalCasePageVo(
        @Schema(description = "筛选后的总条数")
        long total,
        @Schema(description = "页码（从 1 起）")
        int page,
        @Schema(description = "每页条数（上限 200）")
        int size,
        @Schema(description = "本页用例行")
        List<EvalCaseRowVo> rows,
        @Schema(description = "当前评估集（无评估集为 null）")
        EvalSetVo set,
        @Schema(description = "分类计数")
        Object counts) {
}
