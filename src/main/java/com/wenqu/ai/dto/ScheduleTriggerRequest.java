package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 手动触发定时任务请求。 */
@Schema(description = "手动触发调度任务请求")
@Data
public class ScheduleTriggerRequest  {
    @Schema(description = "任务名（调度中心注册的任务标识）")
    private String name;
}
