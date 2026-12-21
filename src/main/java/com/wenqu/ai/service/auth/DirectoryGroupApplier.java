package com.wenqu.ai.service.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.GroupMemberMapper;
import com.wenqu.ai.mapper.IdentityProviderMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.GroupMember;
import com.wenqu.ai.model.IdentityProvider;
import com.wenqu.ai.model.User;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import com.wenqu.ai.service.user.UserRoleService;

/**
 * LDAP 目录同步的组变更裁决与成员事实源对齐（从 {@link DirectorySyncService#applyGroups} 抽出）。
 */
@Component
@RequiredArgsConstructor
final class DirectoryGroupApplier {

    private final GroupMemberMapper groupMemberMapper;
    private final IdentityMappingService mappingService;
    private final UserRoleService userRoleService;
    private final UserMapper userMapper;

    static List<IdentityProvider> enabledLdap(IdentityProviderMapper providerMapper) {
        return providerMapper.selectList(new LambdaQueryWrapper<IdentityProvider>()
                .eq(IdentityProvider::getType, "ldap")
                .eq(IdentityProvider::getEnabled, 1));
    }

    /** 组变更 → 裁决引擎（唯一胜者 grant；本 provider 其它组规则拿到的 idp 角色回收）+ 成员事实源对齐 */
    void applyGroups(String providerId, String uid, List<String> groups) {
        // 成员事实源对齐（c_ai_group_member）：远端组 → 落行/清行
        Set<String> current = syncMembers(providerId, uid, groups, groupMemberMapper);
        // 裁决：唯一胜者 grant；本 provider 其他已映射组的 idp 角色行回收（手动行不动）
        IdentityMappingService.GroupDecision d = mappingService.resolveBest(providerId, groups);
        Set<String> keep = applyDecision(providerId, uid, d, userRoleService, userMapper);
        revokeStaleRoles(providerId, uid, keep, mappingService, userRoleService);
    }

    private static Set<String> syncMembers(String providerId, String uid, List<String> groups,
                                            GroupMemberMapper groupMemberMapper) {
        Set<String> current = new HashSet<>();
        for (var gm : groupMemberMapper.selectList(new LambdaQueryWrapper<GroupMember>()
                .eq(GroupMember::getProviderId, providerId).eq(GroupMember::getUid, uid))) {
            current.add(gm.getExternalGroup());
            if (groups == null || !groups.contains(gm.getExternalGroup())) {
                groupMemberMapper.deleteById(gm.getId());
            }
        }
        insertNewMembers(providerId, uid, groups, current, groupMemberMapper);
        return current;
    }

    private static void insertNewMembers(String providerId, String uid, List<String> groups,
                                         Set<String> current, GroupMemberMapper groupMemberMapper) {
        if (groups == null) { return; }
        for (String gn : groups) {
            if (current.contains(gn)){ continue; }
            GroupMember gm = new GroupMember();
            gm.setId(UUID.randomUUID().toString());
            gm.setProviderId(providerId);
            gm.setExternalGroup(gn);
            gm.setUid(uid);
            try {
                groupMemberMapper.insert(gm);
            } catch (org.springframework.dao.DuplicateKeyException ignored) {
            }
        }
    }

    private static Set<String> applyDecision(String providerId, String uid,
                                              IdentityMappingService.GroupDecision d,
                                              UserRoleService userRoleService, UserMapper userMapper) {
        Set<String> keep = new HashSet<>();
        if (d == null) { return keep; }
        userRoleService.grant(uid, d.roleCode(), "idp");
        keep.add(d.roleCode().toLowerCase());
        applyDepartment(uid, d.departmentId(), userMapper);
        return keep;
    }

    private static void applyDepartment(String uid, String departmentId, UserMapper userMapper) {
        if (departmentId == null || departmentId.isBlank()) { return; }
        User u = userMapper.selectById(uid);
        if (u != null && !departmentId.equals(u.getDepartmentId())) {
            u.setDepartmentId(departmentId);
            userMapper.updateById(u);
        }
    }

    private static void revokeStaleRoles(String providerId, String uid, Set<String> keep,
                                         IdentityMappingService mappingService, UserRoleService userRoleService) {
        for (var rule : mappingService.listByProvider(providerId)) {
            String rc = rule.roleCode();
            if (rc == null || rc.isBlank() || keep.contains(rc.toLowerCase())){ continue; }
            userRoleService.revokeIdpRole(uid, rc);
        }
    }
}
