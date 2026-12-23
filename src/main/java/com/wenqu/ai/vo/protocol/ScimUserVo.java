package com.wenqu.ai.vo.protocol;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** SCIM User 资源（externalId 仅在有绑定时出现）。 */
@Schema(description = "SCIM User 资源（externalId 仅在有绑定时出现）。")
public record ScimUserVo(
        @Schema(description = "schema 列表")
        List<String> schemas,
        @Schema(description = "标识")
        String id,
        @Schema(description = "用户名")
        String userName,
        @Schema(description = "显示名")
        String displayName,
        @Schema(description = "是否启用")
        boolean active,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "外部 ID")
        String externalId,
        @Schema(description = "元信息")
        ScimMetaVo meta
) {
}
