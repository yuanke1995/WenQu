package com.wenqu.ai.vo.protocol;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** SCIM Schemas / ResourceTypes 条目。 */
@Schema(description = "SCIM Schemas / ResourceTypes 条目。")
public record ScimSchemaResourceVo(
        @Schema(description = "标识")
        String id,
        @Schema(description = "名称")
        String name,
        @Schema(description = "endpoint")
        String endpoint,
        @Schema(description = "结构")
        String schema,
        @Schema(description = "schema 列表")
        List<String> schemas
) {
    public ScimSchemaResourceVo(String id, String name, String endpoint, List<String> schemas) {
        this(id, name, endpoint, null, schemas);
    }
}
