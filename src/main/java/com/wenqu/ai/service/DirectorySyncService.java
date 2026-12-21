package com.wenqu.ai.service;

import com.wenqu.ai.mapper.IdentityProviderMapper;
import com.wenqu.ai.mapper.GroupMemberMapper;
import com.wenqu.ai.mapper.SyncJobLogMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.IdentityProvider;
import com.wenqu.ai.model.SyncJobLog;
import com.wenqu.ai.model.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * LDAP/AD 目录定时同步（diff → 建/禁/映射联动），SCIM 推送之外的另一条目录数据源。
 * <p>
 * 调度：Spring @Scheduled（60s 一跳，检查每个 enabled LDAP provider 的
 * {@code syncIntervalMinutes} 到点没有；到点即跑），另提供管理员手动触发端点。
 * <p>
 * 每轮 diff（externalId=dn 绑定 {@code c_ai_user_identity}）：
 * <ol>
 *   <li>远端有、本地无 → 建号（不设密码；default_role grant idp 行；入组落成员事实源）；</li>
 *   <li>远端有、本地有 → 同步显示名/状态；组变更按 {@link IdentityMappingService#resolveBest}
 *       裁决（priority 最大者胜，唯一胜者 grant，其余 idp 角色行回收——手动行永不动）；</li>
 *   <li>本地启用但远端消失 → 禁用（D4：disable 可恢复；最后管理员防自锁同成员管理口径）；</li>
 *   <li>一轮一条 {@code c_ai_sync_job_log}（source_type=ldap）。</li>
 * </ol>
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DirectorySyncService {
    /** 统一审计事件：同一份格式串派生日志与结构化事件，不再两处抄 */
    private final AuditService audit;


    private final IdentityProviderMapper providerMapper;
    private final LdapDirectoryService ldap;
    private final UserMapper userMapper;
    private final IdentityService identityService;
    private final ExternalUserService externalUserService;
    private final UserRoleService userRoleService;
    private final IdentityMappingService mappingService;
    private final GroupMemberMapper groupMemberMapper;
    private final SyncJobLogMapper syncLogMapper;

    /** 上次同步时间（providerId → epoch ms），进程内存即可（重启后重跑一轮 diff 无副作用） */
    private final Map<String, Long> lastRunAt = new HashMap<>();

    @EventListener(ApplicationReadyEvent.class)
    public void ready() {
        log.info("[LDAP] 目录同步调度已就绪（每分钟检查 provider 的 syncIntervalMinutes）");
    }

    /** 每分钟跳一次：到点的 provider 逐个同步；单个失败不影响其他 provider */
    @Scheduled(fixedDelay = 60_000, initialDelay = 120_000)
    public void tick() {
        for (IdentityProvider p : enabledLdap()) {
            LdapDirectoryService.LdapConfig c;
            try {
                c = ldap.config(p);
            } catch (Exception e) {
                log.warn("[LDAP] config 解析失败，跳过 provider={}: {}", p.getId(), e.getMessage());
                continue;
            }
            long intervalMs = Math.max(5, c.syncIntervalMinutes()) * 60_000L;
            long last = lastRunAt.getOrDefault(p.getId(), 0L);
            if (System.currentTimeMillis() - last < intervalMs){ continue; }
            lastRunAt.put(p.getId(), System.currentTimeMillis());
            try {
                syncProvider(p);
            } catch (Exception e) {
                log.error("[LDAP] 定时同步失败 provider={}", p.getId(), e);
            }
        }
    }

    /** 管理员手动触发（「立即同步」按钮），同步完成后回日志摘要 */
    public SyncJobLog syncNow(IdentityProvider p) {
        lastRunAt.put(p.getId(), System.currentTimeMillis());
        return syncProvider(p);
    }

    // ==================== diff 同步 ====================

    private SyncJobLog syncProvider(IdentityProvider p) {
        // 同步建出来的成员必须落在认证源自己的租户里，判据与理由见 ExternalUserService.inProviderTenant
        return externalUserService.inProviderTenant(p.getId(), () -> syncProviderScoped(p));
    }

    private SyncJobLog syncProviderScoped(IdentityProvider p) {
        SyncCounts counts = new SyncCounts();
        List<String> errors = new ArrayList<>();
        List<LdapDirectoryService.LdapUser> remote;
        try {
            remote = ldap.fetchUsers(p);
        } catch (Exception e) {
            return logResult(p, 0, 0, 0, "failed", "拉取目录失败: " + e.getMessage());
        }
        Set<String> seenExternalIds = syncRemoteUsers(p, remote, counts, errors);
        counts.disabled = disableMissingUsers(p, seenExternalIds, errors);
        String status = errors.isEmpty() ? "success" : (counts.total() > 0 ? "partial" : "failed");
        String detail = "users=" + remote.size()
                + (errors.isEmpty() ? "" : "; errors: " + String.join("; ", errors));
        return logResult(p, counts.created, counts.updated, counts.disabled, status, detail);
    }

    private Set<String> syncRemoteUsers(IdentityProvider p, List<LdapDirectoryService.LdapUser> remote,
                                        SyncCounts counts, List<String> errors) {
        Set<String> seenExternalIds = new HashSet<>();
        for (LdapDirectoryService.LdapUser lu : remote) {
            seenExternalIds.add(lu.externalId());
            try {
                syncOneRemoteUser(p, lu, counts);
            } catch (Exception e) {
                errors.add(lu.uid() + ": " + e.getMessage());
                log.warn("[LDAP] 用户同步失败 uid={} provider={}: {}", lu.uid(), p.getId(), e.getMessage());
            }
        }
        return seenExternalIds;
    }

    private void syncOneRemoteUser(IdentityProvider p, LdapDirectoryService.LdapUser lu, SyncCounts counts) {
        User local = findByExternal(p.getId(), lu.externalId());
        if (local == null) {
            local = createLocalUser(p, lu);
            counts.created++;
        } else {
            updateExistingUser(local, lu, counts);
        }
        DirectoryGroupApplier.applyGroups(p.getId(), local.getUid(), lu.groups(),
                groupMemberMapper, mappingService, userRoleService, userMapper);
    }

    private void updateExistingUser(User local, LdapDirectoryService.LdapUser lu, SyncCounts counts) {
        if (lu.displayName() != null && !lu.displayName().isBlank()
                && !lu.displayName().equals(local.getUsername())) {
            local.setUsername(lu.displayName());
            userMapper.updateById(local);
            counts.updated++;
        }
        if (local.getStatus() != null && local.getStatus() == 0) {
            local.setStatus(1); // 远端仍在 → 恢复启用（回收上一轮的离员禁用）
            userMapper.updateById(local);
            counts.updated++;
        }
    }

    /** 本地启用但目录里已消失 → 禁用（D4 disable；防自锁：最后管理员跳过并记明细） */
    private int disableMissingUsers(IdentityProvider p, Set<String> seenExternalIds, List<String> errors) {
        int disabled = 0;
        for (var binding : identityService.listOfProvider(p.getId())) {
            if (seenExternalIds.contains(binding.getExternalId())){ continue; }
            User u = userMapper.selectById(binding.getUid());
            if (u == null || (u.getStatus() != null && u.getStatus() == 0)){ continue; }
            if (userRoleService.isAdmin(u.getUid()) && userRoleService.isLastAdminAccount()) {
                errors.add("离员禁用跳过（最后管理员防自锁）: " + u.getUid());
                continue;
            }
            u.setStatus(0);
            userMapper.updateById(u);
            disabled++;
            audit.record("[AUDIT] LDAP 离员禁用 provider={} uid={}", p.getId(), u.getUid());
        }
        return disabled;
    }

    private static final class SyncCounts {
        private int created;
        private int updated;
        private int disabled;

        private int total() {
            return created + updated + disabled;
        }
    }

    private User createLocalUser(IdentityProvider p, LdapDirectoryService.LdapUser lu) {
        String uid = externalUserService.ensureUniqueUid(
                externalUserService.sanitizeUid("ldap", lu.uid()), lu.externalId());
        String username = externalUserService.ensureUniqueUsername(
                lu.displayName() == null ? lu.uid() : lu.displayName(), lu.externalId());
        User u = new User();
        u.setUid(uid);
        u.setUsername(username);
        u.setStatus(1);
        u.setLoginFailCount(0);
        userMapper.insert(u);
        identityService.bind(uid, p.getId(), lu.externalId());
        String defaultRole = p.getDefaultRole();
        if (defaultRole != null && !defaultRole.isBlank()) {
            try {
                userRoleService.grant(uid, defaultRole, "idp");
            } catch (Exception e) {
                log.warn("[LDAP] 默认角色授予失败 uid={} role={}: {}", uid, defaultRole, e.getMessage());
            }
        }
        audit.record("[AUDIT] LDAP 自动建档 provider={} uid={} dn={}", p.getId(), uid, lu.externalId());
        return u;
    }

    private User findByExternal(String providerId, String externalId) {
        String uid = identityService.uidOfExternal(providerId, externalId);
        return uid == null ? null : userMapper.selectById(uid);
    }

    private List<IdentityProvider> enabledLdap() {
        return DirectoryGroupApplier.enabledLdap(providerMapper);
    }

    private SyncJobLog logResult(IdentityProvider p, int created, int updated, int disabled,
                                 String status, String detail) {
        SyncJobLog l = new SyncJobLog();
        l.setId(UUID.randomUUID().toString());
        l.setSourceType("ldap");
        l.setSourceId(p.getId());
        l.setUsersCreated(created);
        l.setUsersUpdated(updated);
        l.setUsersDisabled(disabled);
        l.setStatus(status);
        l.setDetail(detail == null || detail.length() <= 2000 ? detail : detail.substring(0, 2000));
        try {
            syncLogMapper.insert(l);
        } catch (Exception e) {
            log.warn("[LDAP] 同步日志写入失败 provider={}: {}", p.getId(), e.getMessage());
        }
        audit.record("[AUDIT] LDAP 同步完成 provider={} status={} created={} updated={} disabled={}",
                p.getId(), status, created, updated, disabled);
        return l;
    }
}
