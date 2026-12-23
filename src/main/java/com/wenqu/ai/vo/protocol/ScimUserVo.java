package com.wenqu.ai.vo.protocol;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonInclude;

/** SCIM User 资源（externalId 仅在有绑定时出现）。 */
public record ScimUserVo(
        List<String> schemas,
        String id,
        String userName,
        String displayName,
        boolean active,
        @JsonInclude(JsonInclude.Include.NON_NULL) String externalId,
        ScimMetaVo meta) {
}
