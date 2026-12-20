package com.wenqu.ai.vo.agent;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;

/** 智能体配置版本历史行（config/changes 是动态键值，保持 Map）。 */
@Schema(description = "智能体配置版本历史行")
public record AgentVersionVo(
        @Schema(description = "版本号（越大越新）")
        Integer version,
        @Schema(description = "落版原因（创建/保存/回滚自 vN）")
        String reason,
        @Schema(description = "操作人 uid")
        String operator,
        @Schema(description = "落版时刻")
        String createTime,
        @Schema(description = "该版本的完整配置快照（HTTP 工具凭据已脱敏）")
        Map<String, Object> config,
        @Schema(description = "相对上一版的字段级变更（field/label/from/to）")
        List<Map<String, Object>> changes,
        @Schema(description = "是否为当前版本（最新一条）")
        boolean current,
        @Schema(description = "内容是否与现状一致（回滚到它等于没变）")
        boolean identical) {
}
