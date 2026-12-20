package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

/** 会话级权限档位设置结果。 */
@Schema(description = "会话级权限档位设置结果")
public record SessionPermissionVo(
        @Schema(description = "实际生效的档位码：research=仅可查看 / standard=工作区内修改 / autonomous=完全权限；空=跟随智能体")
        String permissionPreset) {
}
