package com.wenqu.ai.vo.document;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 解析队列统计。
 * <p>{@code capacity} 恒出；{@code executorActive/executorQueue} 只在统计行非空时出现。
 */
@Schema(description = "解析队列统计（排队/执行/作废与容量）")
public record ParseQueueStatsVo(
        @Schema(description = "排队中的任务数（含等待重试）") long queued,
        @Schema(description = "正在执行的任务数") long running,
        @Schema(description = "终态失败（作废）的任务数") long dead,
        @Schema(description = "队列容量上限，超过则拒绝新上传") int capacity,
        @Schema(description = "线程池当前活跃线程数（统计行缺失时不返回）")
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer executorActive,
        @Schema(description = "线程池当前排队任务数（统计行缺失时不返回）")
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer executorQueue) {
}
