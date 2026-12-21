package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import com.wenqu.ai.model.RetrievalEvalSet;

import java.time.LocalDateTime;

/** 评估集视图（列表 / 当前集 / 详情内嵌共用）。 */
@Schema(description = "评估集视图（列表 / 当前集 / 详情内嵌共用）")
public record EvalSetVo(
        @Schema(description = "评估集 ID")
        String id,
        @Schema(description = "名称")
        String name,
        @Schema(description = "版本号（同一作用域内递增）")
        Integer version,
        @Schema(description = "作用域知识库（空=全库）")
        String scopeKbId,
        @Schema(description = "生成时刻")
        LocalDateTime generatedAt,
        @Schema(description = "来源：generated=回放生成 manual=手工 regression=回归回流")
        String source,
        @Schema(description = "生成时剔除的已失效期望块数")
        Integer staleExpected,
        @Schema(description = "作为历史对比锚点的运行 ID（未设为 null）")
        String baselineRunId,
        @Schema(description = "备注")
        String note,
        @Schema(description = "创建人 uid")
        String createdBy,
        @Schema(description = "创建时间")
        LocalDateTime createTime,
        @Schema(description = "更新时间")
        LocalDateTime updateTime) {

    /** 从实体映射。 */
    public static EvalSetVo from(RetrievalEvalSet s) {
        if (s == null){ return null; }
        return new EvalSetVo(
                s.getId(),
                s.getName(),
                s.getVersion(),
                s.getScopeKbId(),
                s.getGeneratedAt(),
                s.getSource(),
                s.getStaleExpected(),
                s.getBaselineRunId(),
                s.getNote(),
                s.getCreatedBy(),
                s.getCreateTime(),
                s.getUpdateTime());
    }
}
