package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** SCIM 资源 meta。 */
@Schema(description = "SCIM 资源 meta。")
public record ScimMetaVo(
        @Schema(description = "资源类型")
        String resourceType,
        @Schema(description = "资源地址")
        String location
) {
}
