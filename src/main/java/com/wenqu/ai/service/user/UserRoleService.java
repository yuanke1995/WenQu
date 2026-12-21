package com.wenqu.ai.service.user;

import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.UserRoleMapper;
import com.wenqu.ai.model.UserRole;
import jakarta.annotation.PostConstruct;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.org.RoleService;
import com.wenqu.ai.service.session.ReplicaCoordination;

/**
 * 用户-角色多角色服务（RBAC 并集判定核心）。
 * <p>
 * 数据落在 {@code c_ai_user_role}（(uid, role_code) 复合主键），取代 {@code c_ai_user.role} 单值列。
 * 判定口径：
 * <ul>
 *   <li><b>管理员级</b>：任一角色为管理员级（{@link RoleService#isAdminCode}，含 admin_flag=1）即管理员——并集放大权限，无角色取小；</li>
 *   <li><b>主角色</b>（JWT claim / 展示 / 日志用）：首个管理员级角色，否则首个角色，否则 {@code user}——
 *       鉴权<b>不</b>依赖它，只读端点与展示用；</li>
 *   <li><b>无角色行</b>：视为 {@code user}（与单角色列时代「空=普通用户」口径一致，fail-safe）。</li>
 * </ul>
 * 缓存：60s 进程内 TTL（与 {@code UserContextInterceptor} 用户档案缓存同口径），角色变更最迟 60s 生效；
 * 本服务内所有写操作即时失效对应 uid。
 * <p>
 * 多副本一致性：写操作（{@code setManualRoles}/{@code grant}/{@code revokeIdpRole}/{@code removeAll}）
 * 经 {@code ReplicaCoordination} 广播让其它副本当场失效对应 uid——SCIM/LDAP 自动授权与成员管理
 * 不再依赖 60s TTL 或重启才在别的副本生效。广播失败不阻断写操作（TTL 兜底）。
 *
 * <p>本类保留对外 API，具体读写与缓存实现在 {@link UserRoleStore} / {@link UserRoleCacheInvalidator}。
 *
 * @author yuanke
 */
@Service
public class UserRoleService {

    /** 跨副本用户角色失效广播频道（payload.uid；本副本自己发的已被原语层滤掉） */
    public static final String CHANNEL_USER_ROLE_INVALIDATE = "rbac:user-role-invalidate";

    private final UserRoleStore store;

    public UserRoleService(AuditService audit, UserRoleMapper mapper, RoleService roleService,
                           UserMapper userMapper, ReplicaCoordination replicaCoordination) {
        this.store = new UserRoleStore(mapper, roleService, audit, replicaCoordination);
    }

    /** 启动即订阅：别的副本改了某人的角色，本副本当场逐出该 uid（订阅失败只告警，退化为仅 TTL） */
    @PostConstruct
    void subscribeReplicaInvalidation() {
        store.listen();
    }

    /**
     * 批量取多个账号的角色行（按 uid 分组）。
     * <p>成员页一页 20 人要显示「角色与来源」，逐人查角色行就是 20 次查询——这里一次取回。
     * <p>过期行当场不认，与 {@link #rolesOf} 的判定口径一致（读侧即滤，不给僵尸角色续命）。
     */
    public Map<String, List<UserRole>> roleRowsOfUids(Collection<String> uids) {
        return store.roleRowsOfUids(uids);
    }

    /** 用户的角色集合（真实用户无角色行 → ["user"]；SYSTEM/空 → 空表，fail-closed） */
    public List<String> rolesOf(String uid) {
        return store.rolesOf(uid);
    }

    /** 是否管理员级（任一角色命中） */
    public boolean isAdmin(String uid) {
        return store.isAdmin(uid);
    }

    /** 主角色：首个管理员级角色，否则首个，否则 user（JWT claim / 展示 / 审计日志用） */
    public String primaryRole(String uid) {
        return store.primaryRole(uid);
    }

    /**
     * 全量替换某用户的手动角色（成员管理编辑口径）。
     * <p>仅覆盖 {@code granted_by='manual'} 行；{@code idp} 行（组映射/目录同步授予）不动——
     * D1 决策：IdP 权威，手动角色不被静默覆盖，反之 IdP 行也不被手动编辑清掉。
     *
     * @param codes 角色编码集（须存在于角色表且启用；空集合=清空手动角色，回落 user）
     */
    @Transactional
    public void setManualRoles(String uid, Collection<String> codes) {
        setManualRoles(uid, codes, Map.of());
    }

    /**
     * 全量替换手动角色（C1 重载：带到期时刻）。{@code expires} 键=角色编码、值=到期时刻；
     * 未提及的角色行永久（expire_at=NULL）。临时授权回收三重保险：读侧即滤（loadRoles）、
     * 定时清行（{@link #sweepExpired}）、广播让各副本当场逐出缓存。
     */
    @Transactional
    public void setManualRoles(String uid, Collection<String> codes, Map<String, LocalDateTime> expires) {
        store.setManualRoles(uid, codes, expires);
    }

    /**
     * 授予单角色（服务内部建档用：OIDC 默认角色/初始化超管；granted_by 可传 manual 或 idp）。
     * 只删同来源行（delete 不按 granted_by 通吃）；异源行冲突（复合主键）时按来源保位：
     * IdP 权威不覆盖手动，手动授权遇到同点 idp 行则角色已在位（结果等价，来源保持 idp，
     * 成员页按只读口径展示）。
     */
    @Transactional
    public void grant(String uid, String roleCode, String grantedBy) {
        store.grant(uid, roleCode, grantedBy);
    }

    /**
     * 撤销某用户的一个 IdP 授予角色（组移除/组删除联动）：只删 {@code granted_by='idp'} 行，
     * 手动行不动——D1 决策的对偶：IdP 权威不覆盖手动，手动也不挡 IdP 回收。
     */
    @Transactional
    public void revokeIdpRole(String uid, String roleCode) {
        store.revokeIdpRole(uid, roleCode);
    }

    /** 删除用户的全部角色行（账号删除/离职回收时级联清理） */
    public void removeAll(String uid) {
        store.removeAll(uid);
    }

    /**
     * 持有某角色的用户数（删除角色的守门依据）。
     * <p>过期行不算：一条已失效的临时授权不该继续把角色钉成「删不掉」。
     */
    public long countOfRole(String roleCode) {
        return store.countOfRole(roleCode);
    }

    /** 持有任一给定角色的 uid 清单（按角色圈定收件人等场景；去重；过期行不算） */
    public List<String> uidsWithAnyRole(Collection<String> roleCodes) {
        return store.uidsWithAnyRole(roleCodes);
    }

    /**
     * 是否仅剩最后一名管理员级账号（删除/降级守门）：
     * 持有任一管理员级角色（含 admin_flag=1 自定义）的用户数 ≤ 1。
     * <p>过期行不算——到期即失效的授权不构成「还在位的管理员」，判定侧（{@code loadRoles}）
     * 与本处必须同一口径，否则一条早就过期的临时管理员行会长期挡住正常的管理员调整。
     */
    public boolean isLastAdminAccount() {
        return store.isLastAdminAccount();
    }

    /**
     * C1：定时回收已到期角色行（对齐既有 @Scheduled 基建，5 分钟节拍）。
     * 先取受影响 uid 再删：删完逐个广播逐出各副本缓存；审计记条数不记明细（明细在删之前已过期，无泄漏价值）。
     *
     * @return 本轮回收的 (uid, role) 行数
     */
    @Scheduled(fixedDelay = 300_000, initialDelay = 90_000)
    public int sweepExpired() {
        return store.sweepExpired();
    }

    /** 即将过期清单（C1 提醒）：未来 days 天内到期的行（含已过期未清扫的） */
    public List<UserRole> expiringWithinDays(int days) {
        return store.expiringWithinDays(days);
    }

    /** 某用户角色变更后失效缓存（仅本地；跨副本写路径请走写操作内部的统一收口） */
    public void invalidate(String uid) {
        store.invalidate(uid);
    }

    /** 全量失效（角色表结构变化等少见场景） */
    public void invalidateAll() {
        store.invalidateAll();
    }

    /** 供判定工具使用：角色集合中任一为管理员级 */
    public boolean anyAdmin(Collection<String> roles) {
        return store.anyAdmin(roles);
    }

    /** 去重工具（保持顺序） */
    public static List<String> distinct(Collection<String> roles) {
        if (roles == null || roles.isEmpty()){ return List.of(); }
        Set<String> s = new LinkedHashSet<>();
        for (String r : roles) {
            if (r != null && !r.isBlank()){ s.add(r); }
        }
        return List.copyOf(s);
    }
}
