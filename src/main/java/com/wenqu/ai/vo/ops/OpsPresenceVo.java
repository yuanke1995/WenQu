package com.wenqu.ai.vo.ops;

import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/** 在线快照：窗口小时数、在线人数与指定成员的最近活跃时间（Redis 不可用时 count=null 并带 warning）。 */
@Schema(description = "在线快照（Redis 不可用时 count=null 并带 warning）")
public record OpsPresenceVo(
        @Schema(description = "在线窗口小时数（24）")
        long windowHours,
        @Schema(description = "在线人数（Redis 读取失败时为 null）")
        Long count,
        @Schema(description = "指定成员的最近活跃时间（uid → ISO 时间）")
        Map<String, String> users,
        @Schema(description = "降级提示（仅 Redis 读取失败时返回）")
        @JsonInclude(JsonInclude.Include.NON_NULL) String warning) {
}
