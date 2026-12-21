package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 会话置顶/收藏请求。 */
@Schema(description = "会话置顶/收藏请求")
@Data
public class ChatSessionFlagRequest  {
    @Schema(description = "是否置顶")
    private Boolean pinned;
    @Schema(description = "是否收藏")
    private Boolean favorite;
}
