package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 目标模式动作请求。 */
@Schema(description = "目标模式动作请求")
@Data
public class DeepActionRequest  {
    @Schema(description = "动作：pause=暂停 resume=继续 edit/update=修改目标 cancel=取消 delete=删除记录")
    private String action;
    @Schema(description = "修改后的目标（action=edit 时用）")
    private String objective;
}
