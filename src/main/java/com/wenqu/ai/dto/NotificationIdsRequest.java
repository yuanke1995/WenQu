package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 通知批量操作请求（标记已读/未读/删除）。 */
@Schema(description = "通知 ID 清单请求")
@Data
public class NotificationIdsRequest  {
    @Schema(description = "通知 ID 清单")
    private Object ids;
}
