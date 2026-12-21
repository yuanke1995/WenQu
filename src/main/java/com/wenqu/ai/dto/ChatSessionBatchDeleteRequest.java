package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import java.util.List;

/** 会话批量删除请求。 */
@Schema(description = "批量删除会话请求")
@Data
public class ChatSessionBatchDeleteRequest  {
    @Schema(description = "会话 ID 清单")
    private List<Object> ids;
}
