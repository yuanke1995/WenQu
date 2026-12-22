package com.wenqu.ai.dto;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 回答智能体提问请求。 */
@Schema(description = "人在回路提问的作答请求")
@Data
public class HitlAskRequest  {
    @Schema(description = "是否忽略该提问（忽略后模型收到「未作答」说明继续）")
    private Object ignore;
    @Schema(description = "用户的答案清单")
    private List<Object> answers;
}
