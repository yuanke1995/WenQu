package com.wenqu.ai.vo.protocol;

import java.util.List;

/** SCIM Group 资源。 */
public record ScimGroupVo(
        List<String> schemas,
        String id,
        String displayName,
        List<ScimGroupMemberVo> members,
        ScimMetaVo meta) {
}
