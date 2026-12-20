package com.wenqu.ai.vo.audit;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/** 审计哈希链校验结果。 */
@Schema(description = "审计哈希链校验结果")
public record AuditVerifyVo(
        @Schema(description = "链是否完好（true=未发现问题）") boolean ok,
        @Schema(description = "问题明细（结构 {replica,problem}）") List<Map<String, Object>> problems,
        @Schema(description = "启动以来因队列满丢弃的事件数（丢弃即断链，须如实展示）") long droppedSinceStart) {
}
