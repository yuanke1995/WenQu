package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 个人侧栏布局保存请求。 */
@Data
@Schema(description = "个人侧栏布局请求")
public class MenuLayoutRequest {
    @Schema(description = "菜单 ID 顺序")
    private Object order;
    @Schema(description = "隐藏的菜单 ID 清单")
    private Object hidden;
    @Schema(description = "是否恢复默认布局")
    private Object reset;
}
