package com.wenqu.ai.vo.hitl;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 待批计划卡。
 * <p>{@code planBase*} 五个血缘字段只在记录带血缘时出现，故按非空下发。
 */
@Schema(description = "待批计划卡")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record HitlPlanCardVo(
        @Schema(description = "计划卡 ID（裁决时回传）") String planApprovalId,
        @Schema(description = "归属轮次 ID") String turnId,
        @Schema(description = "当前版本计划正文（= versions 末项）") String plan,
        @Schema(description = "本轮版本链（旧→新）") List<HitlPlanVersionVo> versions,
        @Schema(description = "重新计划血缘：来源计划卡 ID（无血缘时不返回）") String planBaseId,
        @Schema(description = "重新计划血缘：来源版本号（无血缘时不返回）") Integer planBaseVersion,
        @Schema(description = "重新计划血缘：来源版本已完成项数（无血缘时不返回）") Integer planBaseDone,
        @Schema(description = "重新计划血缘：来源版本总项数（无血缘时不返回）") Integer planBaseTotal,
        @Schema(description = "重新计划血缘：来源版本失败项数（无血缘时不返回）") Integer planBaseFailed,
        @Schema(description = "等待窗口（毫秒）") long timeoutMs,
        @Schema(description = "剩余等待时间（毫秒）") long remainingMs,
        @Schema(description = "创建时刻（毫秒时间戳）") long createdAt,
        @Schema(description = "是否已过等待窗口（恒 false：过期的卡不重建）") boolean expired,
        @Schema(description = "是否还有人接这次裁决") boolean live) {
}
