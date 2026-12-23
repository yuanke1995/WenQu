package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** SCIM Group member 条目。 */
@Schema(description = "SCIM Group member 条目。")
public record ScimGroupMemberVo(
        @Schema(description = "成员 ID")
        String value,
        @Schema(description = "显示名")
        String display
) {
}
