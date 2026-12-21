package com.wenqu.ai.service.user;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.UserRoleMapper;
import com.wenqu.ai.model.UserRole;
import com.wenqu.ai.util.RequestUser;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.org.RoleService;
import com.wenqu.ai.service.session.ReplicaCoordination;
import com.wenqu.ai.service.org.RoleCommandSupport;

/**
 * 用户-角色数据访问与判定核心（从 {@link UserRoleService} 抽出）。
 *
 * <p>职责：角色行查询/写入/到期回收，以及管理员级、主角色、过期行过滤等判定口径。
 * 缓存命中与跨副本失效委托给 {@link UserRoleCacheInvalidator}。
 */
@Slf4j
final class UserRoleStore {

    private final UserRoleMapper mapper;
    private final RoleService roleService;
    private final AuditService audit;
    private final UserRoleCacheInvalidator invalidator;

    UserRoleStore(UserRoleMapper mapper, RoleService roleService, AuditService audit,
                  ReplicaCoordination replicaCoordination) {
        this.mapper = mapper;
        this.roleService = roleService;
        this.audit = audit;
        this.invalidator = new UserRoleCacheInvalidator(replicaCoordination);
    }

    void listen() {
        invalidator.listen();
    }

    /**
     * 批量取多个账号的角色行（按 uid 分组）。
     * <p>成员页一页 20 人要显示「角色与来源」，逐人查角色行就是 20 次查询——这里一次取回。
     * <p>过期行当场不认，与 {@link #rolesOf} 的判定口径一致（读侧即滤，不给僵尸角色续命）。
     */
    Map<String, List<UserRole>> roleRowsOfUids(Collection<String> uids) {
        Map<String, List<UserRole>> out = new LinkedHashMap<>();
        if (uids == null || uids.isEmpty()){ return out; }
        List<UserRole> rows = mapper.selectList(
                new LambdaQueryWrapper<UserRole>().in(UserRole::getUid, uids));
        LocalDateTime now = LocalDateTime.now();
        for (UserRole r : rows) {
            if (r.getExpireAt() != null && r.getExpireAt().isBefore(now)){ continue; }
            out.computeIfAbsent(r.getUid(), k -> new ArrayList<>()).add(r);
        }
        return out;
    }

    /** 用户的角色集合（真实用户无角色行 → ["user"]；SYSTEM/空 → 空表，fail-closed） */
    List<String> rolesOf(String uid) {
        if (uid == null || uid.isBlank() || RequestUser.SYSTEM.equals(uid)) {
            return List.of();
        }
        return invalidator.resolve(uid, () -> loadRoles(uid));
    }

    private List<String> loadRoles(String uid) {
        try {
            List<UserRole> rows = mapper.selectList(new LambdaQueryWrapper<UserRole>()
                    .eq(UserRole::getUid, uid));
            // C1：过期行当场不认（定时回收是 5 分钟粒度的清理，判定必须即刻生效——回收窗口内不给僵尸角色续命）
            rows.removeIf(r -> r.getExpireAt() != null && r.getExpireAt().isBefore(LocalDateTime.now()));
            if (rows.isEmpty()){ return List.of("user"); }
            // 稳定序：管理员级在前（主角色裁决），同级按授予时间
            Map<Boolean, Set<String>> split = new LinkedHashMap<>();
            split.put(Boolean.TRUE, new LinkedHashSet<>());
            split.put(Boolean.FALSE, new LinkedHashSet<>());
            for (UserRole r : rows) {
                split.get(roleService.isAdminCode(r.getRoleCode())).add(r.getRoleCode());
            }
            List<String> out = new ArrayList<>(split.get(Boolean.TRUE));
            out.addAll(split.get(Boolean.FALSE));
            return List.copyOf(out);
        } catch (Exception e) {
            // 表未就绪/查询异常：按普通用户降级，不放权（fail-closed），但留痕
            log.warn("[USER-ROLE] 角色查询失败 uid={}（按 user 降级）：{}", uid, e.getMessage());
            return List.of("user");
        }
    }

    /** 是否管理员级（任一角色命中） */
    boolean isAdmin(String uid) {
        for (String r : rolesOf(uid)) {
            if (roleService.isAdminCode(r)){ return true; }
        }
        return false;
    }

    /** 主角色：首个管理员级角色，否则首个，否则 user（JWT claim / 展示 / 审计日志用） */
    String primaryRole(String uid) {
        List<String> roles = rolesOf(uid);
        return roles.isEmpty() ? "user" : roles.get(0);
    }

    /**
     * 全量替换手动角色（C1 重载：带到期时刻）。{@code expires} 键=角色编码、值=到期时刻；
     * 未提及的角色行永久（expire_at=NULL）。
     */
    void setManualRoles(String uid, Collection<String> codes, Map<String, LocalDateTime> expires) {
        if (uid == null || uid.isBlank()){ throw new BizException("用户不能为空"); }
        Set<String> normalized = new LinkedHashSet<>();
        if (codes != null) {
            for (String c : codes) {
                if (c == null || c.isBlank()){ continue; }
                String code = c.trim().toLowerCase();
                if (!roleService.existsActive(code)) {
                    throw new BizException("角色「" + code + "」不存在或已停用，请在权限管理中创建或改用其它角色");
                }
                normalized.add(code);
            }
        }
        mapper.delete(new LambdaQueryWrapper<UserRole>()
                .eq(UserRole::getUid, uid).eq(UserRole::getGrantedBy, "manual"));
        for (String code : normalized) {
            UserRole r = new UserRole();
            r.setUid(uid);
            r.setRoleCode(code);
            r.setGrantedBy("manual");
            LocalDateTime expireAt = expires.get(code);
            if (expireAt != null){ r.setExpireAt(expireAt); }
            try {
                mapper.insert(r);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                // 同角色已有 idp 行：复合主键冲突，跳过（幂等，不重复授）
            }
        }
        invalidator.invalidateAndBroadcast(uid);
        // C1：临时授权在审计里显形（哪天到期一清二楚）
        Map<String, LocalDateTime> tmp = new LinkedHashMap<>(expires);
        tmp.keySet().retainAll(normalized);
        audit.record("[AUDIT] 设置用户角色 uid={} roles={} expires={}", uid, normalized,
                tmp.isEmpty() ? "永久" : tmp.toString());
    }

    /** 授予单角色（服务内部建档用；granted_by 可传 manual 或 idp）。 */
    void grant(String uid, String roleCode, String grantedBy) {
        if (roleCode == null || roleCode.isBlank()){ return; }
        String src = grantedBy == null || grantedBy.isBlank() ? "manual" : grantedBy.trim().toLowerCase();
        mapper.delete(new LambdaQueryWrapper<UserRole>()
                .eq(UserRole::getUid, uid)
                .eq(UserRole::getRoleCode, roleCode.trim().toLowerCase())
                .eq(UserRole::getGrantedBy, src));
        UserRole r = new UserRole();
        r.setUid(uid);
        r.setRoleCode(roleCode.trim().toLowerCase());
        r.setGrantedBy(src);
        try {
            mapper.insert(r);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 同点异源行已在位：按 D1 不覆盖（IdP 不吃手动、手动也不吃 IdP），角色结果等价
            log.info("[USER-ROLE] grant 遇同点异源行（uid={} code={} 本来源={}），按 D1 保位不覆盖", uid, roleCode, src);
        }
        invalidator.invalidateAndBroadcast(uid);
        // SCIM/LDAP/OIDC 的自动授权变更也要留痕（grantedBy 区分来源）
        audit.record("[AUDIT] 授予角色 uid={} code={} grantedBy={}", uid, r.getRoleCode(), r.getGrantedBy());
    }

    /** 撤销某用户的一个 IdP 授予角色（组移除/组删除联动）：只删 {@code granted_by='idp'} 行。 */
    void revokeIdpRole(String uid, String roleCode) {
        if (uid == null || uid.isBlank() || roleCode == null || roleCode.isBlank()){ return; }
        mapper.delete(new LambdaQueryWrapper<UserRole>()
                .eq(UserRole::getUid, uid)
                .eq(UserRole::getRoleCode, roleCode.trim().toLowerCase())
                .eq(UserRole::getGrantedBy, "idp"));
        invalidator.invalidateAndBroadcast(uid);
        // G12 对偶：IdP 自动回收（组移除/组删除联动）同样补留痕
        audit.record("[AUDIT] 撤销 IdP 角色 uid={} code={}", uid, roleCode.trim().toLowerCase());
    }

    /** 删除用户的全部角色行（账号删除/离职回收时级联清理） */
    void removeAll(String uid) {
        if (uid == null || uid.isBlank()){ return; }
        mapper.delete(new LambdaQueryWrapper<UserRole>().eq(UserRole::getUid, uid));
        invalidator.invalidateAndBroadcast(uid);
    }

    /** 持有某角色的用户数（删除角色的守门依据；过期行不算）。 */
    long countOfRole(String roleCode) {
        Long n = mapper.selectCount(RoleCommandSupport.activeRoleRows()
                .eq(UserRole::getRoleCode, roleCode));
        return n == null ? 0 : n;
    }

    /** 持有任一给定角色的 uid 清单（去重；过期行不算） */
    List<String> uidsWithAnyRole(Collection<String> roleCodes) {
        if (roleCodes == null || roleCodes.isEmpty()){ return List.of(); }
        List<UserRole> rows = mapper.selectList(RoleCommandSupport.activeRoleRows()
                .in(UserRole::getRoleCode, roleCodes));
        if (rows.isEmpty()){ return List.of(); }
        Set<String> uids = new LinkedHashSet<>();
        for (UserRole r : rows){ uids.add(r.getUid()); }
        return List.copyOf(uids);
    }

    /** 是否仅剩最后一名管理员级账号（删除/降级守门）。 */
    boolean isLastAdminAccount() {
        List<String> adminCodes = roleService.adminCodes();
        if (adminCodes.isEmpty()){ return false; }
        Long n = mapper.selectCount(RoleCommandSupport.activeRoleRows()
                .in(UserRole::getRoleCode, adminCodes));
        return n != null && n <= 1;
    }

    /** C1：定时回收已到期角色行（对齐既有 @Scheduled 基建，5 分钟节拍）。 */
    int sweepExpired() {
        LocalDateTime now = LocalDateTime.now();
        List<UserRole> expired = mapper.selectList(new LambdaQueryWrapper<UserRole>()
                .isNotNull(UserRole::getExpireAt).lt(UserRole::getExpireAt, now));
        if (expired.isEmpty()){ return 0; }
        Set<String> uids = new LinkedHashSet<>();
        for (UserRole r : expired){ uids.add(r.getUid()); }
        mapper.delete(new LambdaQueryWrapper<UserRole>()
                .isNotNull(UserRole::getExpireAt).lt(UserRole::getExpireAt, now));
        for (String uid : uids){ invalidator.invalidateAndBroadcast(uid); }
        audit.record("[AUDIT] 临时授权到期回收 rows={} uids={}", expired.size(), uids);
        return expired.size();
    }

    /** 即将过期清单（C1 提醒）：未来 days 天内到期的行（含已过期未清扫的） */
    List<UserRole> expiringWithinDays(int days) {
        LocalDateTime now = LocalDateTime.now();
        return mapper.selectList(new LambdaQueryWrapper<UserRole>()
                .isNotNull(UserRole::getExpireAt)
                .lt(UserRole::getExpireAt, now.plusDays(Math.max(1, days)))
                .orderByAsc(UserRole::getExpireAt));
    }

    /** 供判定工具使用：角色集合中任一为管理员级 */
    boolean anyAdmin(Collection<String> roles) {
        if (roles == null || roles.isEmpty()){ return false; }
        for (String r : roles) {
            if (roleService.isAdminCode(r)){ return true; }
        }
        return false;
    }

    void invalidate(String uid) {
        invalidator.invalidate(uid);
    }

    void invalidateAll() {
        invalidator.invalidateAll();
    }
}
