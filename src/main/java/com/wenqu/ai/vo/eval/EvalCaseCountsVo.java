package com.wenqu.ai.vo.eval;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

/** 用例列表的分类计数（筛选页签角标）。 */
@Schema(description = "用例列表的分类计数（筛选页签角标）")
public record EvalCaseCountsVo(
        @Schema(description = "全部用例数") int all,
        @Schema(description = "待复核用例数") int pending,
        @Schema(description = "可运行用例数（启用且已确认、答案在范围内）") int runnable,
        @Schema(description = "可评测用例数（启用且已确认）") int evaluable,
        @Schema(description = "答案在范围内（有答案）的用例数")
        @JsonProperty("answerable_in_scope") int answerableInScope,
        @Schema(description = "范围内无答案的用例数")
        @JsonProperty("unanswerable_in_scope") int unanswerableInScope,
        @Schema(description = "范围外用例数")
        @JsonProperty("out_of_scope") int outOfScope,
        @Schema(description = "无权限用例数")
        @JsonProperty("permission_denied") int permissionDenied,
        @Schema(description = "前提错误用例数")
        @JsonProperty("false_premise") int falsePremise,
        @Schema(description = "最近一次运行 recall@5=0 的用例数") int miss,
        @Schema(description = "最近一次运行 0<recall@5<0.5 的用例数") int low,
        @Schema(description = "期望块已失效的用例数") int stale,
        @Schema(description = "未人工确认的用例数") int unverified,
        @Schema(description = "已人工确认的用例数") int verified,
        @Schema(description = "已停用的用例数") int disabled,
        @Schema(description = "带「回归」标签的用例数") int regression) {
}
