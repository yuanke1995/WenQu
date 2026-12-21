package com.wenqu.ai.service.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.wenqu.ai.mapper.GroupMemberMapper;
import com.wenqu.ai.mapper.GroupRoleMappingMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.GroupMember;
import com.wenqu.ai.model.GroupRoleMapping;
import com.wenqu.ai.model.IdentityProvider;
import com.wenqu.ai.model.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.user.UserRoleService;

/**
 * SCIM 组的映射维护与成员联动。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ScimGroupSupport {

    private final AuditService audit;
    private final GroupRoleMappingMapper mappingMapper;
    private final GroupMemberMapper groupMemberMapper;
    private final UserMapper userMapper;
    private final UserRoleService userRoleService;
    private final IdentityService identityService;
    private final ScimSyncLogger syncLogger;

    /** 组 → SCIM 资源（id=external_group；members 从成员事实源回填） */
    Map<String, Object> toScimGroup(GroupRoleMapping g) {
        List<GroupMember> members = groupMemberMapper.selectList(new LambdaQueryWrapper<GroupMember>()
                .eq(GroupMember::getProviderId, g.getProviderId())
                .eq(GroupMember::getExternalGroup, g.getExternalGroup()));
        List<Map<String, Object>> mems = new ArrayList<>();
        for (GroupMember gm : members) {
            mems.add(Map.of("value", gm.getUid(), "display", gm.getUid()));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schemas", List.of(ScimService.SCIM_GROUP_SCHEMA));
        m.put("id", g.getExternalGroup());
        m.put("displayName", g.getExternalGroup());
        m.put("members", mems);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("resourceType", "Group");
        meta.put("location", ScimService.BASE_PATH + "/Groups/" + g.getExternalGroup());
        m.put("meta", meta);
        return m;
    }

    List<GroupRoleMapping> listGroups(IdentityProvider p) {
        return mappingMapper.selectList(new LambdaQueryWrapper<GroupRoleMapping>()
                .eq(GroupRoleMapping::getProviderId, p.getId())
                .orderByAsc(GroupRoleMapping::getExternalGroup));
    }

    GroupRoleMapping requireGroup(IdentityProvider p, String groupId) {
        GroupRoleMapping g = mappingMapper.selectOne(new LambdaQueryWrapper<GroupRoleMapping>()
                .eq(GroupRoleMapping::getProviderId, p.getId())
                .eq(GroupRoleMapping::getExternalGroup, groupId).last("LIMIT 1"));
        if (g == null) {
            throw new ScimService.ScimException(404, "组不存在: " + groupId);
        }
        return g;
    }

    /** 建组（幂等）：登记组名 + 成员落事实源；已配置映射则成员即时授角色/部门 */
    GroupRoleMapping createGroup(IdentityProvider p, JsonNode body) {
        String displayName = text(body, "displayName");
        if (displayName == null) {
            throw new ScimService.ScimException(400, "SCIM Group 缺少必填属性 displayName");
        }
        GroupRoleMapping exist = mappingMapper.selectOne(new LambdaQueryWrapper<GroupRoleMapping>()
                .eq(GroupRoleMapping::getProviderId, p.getId())
                .eq(GroupRoleMapping::getExternalGroup, displayName).last("LIMIT 1"));
        GroupRoleMapping g = exist != null ? exist : newGroupMapping(p, displayName);
        applyMembers(p, g, membersOf(body), true);
        syncLogger.syncLog(p, 0, 0, 0, "createGroup " + displayName);
        return g;
    }

    /** PATCH 组：add/remove members（Entra/Okta 推增量） */
    GroupRoleMapping patchGroup(IdentityProvider p, String groupId, JsonNode body) {
        GroupRoleMapping g = requireGroup(p, groupId);
        JsonNode ops = body.get("Operations");
        if (ops == null) {
            ops = body.get("operations");
        }
        if (ops == null || !ops.isArray()) {
            throw new ScimService.ScimException(400, "PATCH 缺少 Operations");
        }
        for (JsonNode op : ops) {
            String opName = text(op, "op");
            JsonNode value = op.get("value");
            if (opName == null || value == null || !value.isArray()) {
                continue;
            }
            boolean add = "add".equalsIgnoreCase(opName);
            if (add || "remove".equalsIgnoreCase(opName)) {
                applyMembers(p, g, memberValues(value), add);
            }
        }
        syncLogger.syncLog(p, 0, 0, 0, "patchGroup " + groupId);
        return g;
    }

    /** PUT 组：members 全量对齐（diff：新增/移除，再按映射联动） */
    GroupRoleMapping updateGroup(IdentityProvider p, String groupId, JsonNode body) {
        GroupRoleMapping g = requireGroup(p, groupId);
        List<String> target = membersOf(body);
        List<GroupMember> current = groupMemberMapper.selectList(new LambdaQueryWrapper<GroupMember>()
                .eq(GroupMember::getProviderId, p.getId())
                .eq(GroupMember::getExternalGroup, g.getExternalGroup()));
        var currentUids = current.stream().map(GroupMember::getUid).toList();
        for (String uid : target) {
            if (!currentUids.contains(uid)) {
                applyMemberJoin(p, g, uid);
            }
        }
        for (GroupMember gm : current) {
            if (!target.contains(gm.getUid())) {
                applyMemberLeave(p, g, gm.getUid());
            }
        }
        syncLogger.syncLog(p, 0, 0, 0, "updateGroup " + groupId);
        return g;
    }

    /** 删组：清映射与成员，并回收该组授予的 idp 角色 */
    void deleteGroup(IdentityProvider p, String groupId) {
        GroupRoleMapping g = requireGroup(p, groupId);
        List<GroupMember> members = groupMemberMapper.selectList(new LambdaQueryWrapper<GroupMember>()
                .eq(GroupMember::getProviderId, p.getId())
                .eq(GroupMember::getExternalGroup, g.getExternalGroup()));
        for (GroupMember gm : members) {
            applyMemberLeave(p, g, gm.getUid());
        }
        mappingMapper.deleteById(g.getId());
        syncLogger.syncLog(p, 0, 0, 0, "deleteGroup " + groupId);
        audit.record("[AUDIT] SCIM 删组 provider={} group={}", p.getId(), groupId);
    }

    private List<String> membersOf(JsonNode body) {
        return body == null ? List.of() : memberValues(body.get("members"));
    }

    /** 从 members 数组节点提取 value 列表（PATCH 的 value 也是同一形态） */
    private List<String> memberValues(JsonNode members) {
        List<String> out = new ArrayList<>();
        if (members != null && members.isArray()) {
            for (JsonNode m : members) {
                String v = text(m, "value");
                if (v != null && !v.isBlank()) {
                    out.add(v);
                }
            }
        }
        return out;
    }

    private void applyMembers(IdentityProvider p, GroupRoleMapping g, List<String> memberValues, boolean join) {
        for (String v : memberValues) {
            String uid = resolveMemberUid(p, v);
            if (uid == null) {
                log.warn("[SCIM] 组成员 {} 无法解析为本地账号（跳过）group={}", v, g.getExternalGroup());
                continue;
            }
            if (join) {
                applyMemberJoin(p, g, uid);
            } else {
                applyMemberLeave(p, g, uid);
            }
        }
    }

    /** 入组：成员事实源 +（已配置规则时）grant 角色 / 更新部门 */
    private void applyMemberJoin(IdentityProvider p, GroupRoleMapping g, String uid) {
        GroupMember exist = groupMemberMapper.selectOne(new LambdaQueryWrapper<GroupMember>()
                .eq(GroupMember::getProviderId, p.getId())
                .eq(GroupMember::getExternalGroup, g.getExternalGroup())
                .eq(GroupMember::getUid, uid).last("LIMIT 1"));
        if (exist == null) {
            GroupMember gm = new GroupMember();
            gm.setId(UUID.randomUUID().toString());
            gm.setProviderId(p.getId());
            gm.setExternalGroup(g.getExternalGroup());
            gm.setUid(uid);
            groupMemberMapper.insert(gm);
        }
        if (g.getRoleCode() != null && !g.getRoleCode().isBlank()) {
            userRoleService.grant(uid, g.getRoleCode(), "idp");
        }
        if (g.getDepartmentId() != null && !g.getDepartmentId().isBlank()) {
            User u = userMapper.selectById(uid);
            if (u != null && !g.getDepartmentId().equals(u.getDepartmentId())) {
                u.setDepartmentId(g.getDepartmentId());
                userMapper.updateById(u);
            }
        }
    }

    /** 出组：清成员事实源 +（已配置规则时）回收该组授予的 idp 角色行（手动行不动） */
    private void applyMemberLeave(IdentityProvider p, GroupRoleMapping g, String uid) {
        groupMemberMapper.delete(new LambdaQueryWrapper<GroupMember>()
                .eq(GroupMember::getProviderId, p.getId())
                .eq(GroupMember::getExternalGroup, g.getExternalGroup())
                .eq(GroupMember::getUid, uid));
        if (g.getRoleCode() != null && !g.getRoleCode().isBlank()) {
            userRoleService.revokeIdpRole(uid, g.getRoleCode());
        }
    }

    /** 成员 value 三路解析：本地 uid 直认 → 身份绑定 externalId → userName */
    private String resolveMemberUid(IdentityProvider p, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (userMapper.selectById(value) != null) {
            return value;
        }
        String uid = identityService.uidOfExternal(p.getId(), value);
        if (uid != null) {
            return uid;
        }
        User u = userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getUsername, value).last("LIMIT 1"));
        return u == null ? null : u.getUid();
    }

    private GroupRoleMapping newGroupMapping(IdentityProvider p, String displayName) {
        GroupRoleMapping g = new GroupRoleMapping();
        g.setId(UUID.randomUUID().toString());
        g.setProviderId(p.getId());
        g.setExternalGroup(displayName);
        mappingMapper.insert(g);
        audit.record("[AUDIT] SCIM 组登记（映射规则待配置）provider={} group={}", p.getId(), displayName);
        return g;
    }

    private static String text(JsonNode node, String field) {
        if (node == null || field == null) {
            return null;
        }
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        String s = v.asText("");
        return s.isBlank() ? null : s.trim();
    }
}
