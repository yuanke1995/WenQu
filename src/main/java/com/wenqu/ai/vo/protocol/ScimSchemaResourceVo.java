package com.wenqu.ai.vo.protocol;

import java.util.List;

/** SCIM Schemas / ResourceTypes 条目。 */
public record ScimSchemaResourceVo(
        String id,
        String name,
        String endpoint,
        String schema,
        List<String> schemas) {
    public ScimSchemaResourceVo(String id, String name, String endpoint, List<String> schemas) {
        this(id, name, endpoint, null, schemas);
    }
}
