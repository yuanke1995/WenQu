package com.wenqu.ai.vo.protocol;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** SCIM Group 资源。 */
@Schema(description = "SCIM Group 资源。")
public record ScimGroupVo(
        @Schema(description = "schema 列表")
        List<String> schemas,
        @Schema(description = "标识")
        String id,
        @Schema(description = "显示名")
        String displayName,
        @Schema(description = "成员列表")
        List<ScimGroupMemberVo> members,
        @Schema(description = "元信息")
        ScimMetaVo meta
) {
}
