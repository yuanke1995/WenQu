package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;

/** 运行详情（运行行 + 组摘要 + 分群 + 进度 + 门禁 + 期望块标题对照）。 */
@Schema(description = "运行详情（运行行 + 组摘要 + 分群 + 进度 + 门禁）")
public record EvalRunDetailVo(
        @Schema(description = "运行实体")
        EvalRunEntityVo run,
        @Schema(description = "所属评估集")
        EvalSetVo set,
        @Schema(description = "参数组摘要（已解析 JSON 数组）")
        List<Map<String, Object>> groups,
        @Schema(description = "整体指标（已解析）")
        Map<String, Object> metrics,
        @Schema(description = "分群指标（已解析）")
        Map<String, Object> segments,
        @Schema(description = "超时的参数组")
        Object timedOutGroups,
        @Schema(description = "运行进度（running/done/total）")
        Map<String, Object> progress,
        @Schema(description = "门禁结果（未评估为 null）")
        Map<String, Object> gate,
        @Schema(description = "期望块 ID → 标题对照")
        Map<String, Object> refTitles,
        @Schema(description = "已完成用例数")
        Integer done,
        @Schema(description = "总用例数")
        Integer total) {
}
