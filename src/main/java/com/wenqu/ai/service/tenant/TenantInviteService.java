package com.wenqu.ai.service.tenant;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.TenantInviteMapper;
import com.wenqu.ai.mapper.TenantMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.Tenant;
import com.wenqu.ai.model.TenantInvite;
import com.wenqu.ai.model.User;
import com.wenqu.ai.service.auth.AuthService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.user.UserRoleService;
import com.wenqu.ai.util.Hashes;
import com.wenqu.ai.util.SecureTokens;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.auth.LoginVo;
import com.wenqu.ai.vo.join.JoinPreviewVo;
import com.wenqu.ai.vo.tenant.TenantInviteLinkVo;
import com.wenqu.ai.vo.tenant.TenantInviteRowVo;
import lombok.extern.slf4j.Slf4j;

/**
 * 租户邀请。
 *
 * <p>一次性短链：管理员生成链接 → 对方匿名打开 → 填账号密码即落本租户。
 * token 只存 SHA-256，明文只在生成时返回一次（与对外 API Key 同一口径）。
 *
 * <p>接受邀请的顺序「占名额 → 建账号 → 授角色 → 置用尽」收进一个事务：任一步失败整体回滚，
 * 名额不会白耗（替代旧的 releaseSlot 补偿）。占名额的 CAS 仍在事务内先做，两笔同时点同一条
 * 一次性链接只有一笔占到 {@code used_count}，另一笔当场「已用尽」，不会建成两个账号。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class TenantInviteService {

    /** 登录账号：与成员管理同口径的宽松集合（不含空白与路径字符） */
    private static final Pattern UID = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

    private final TenantInviteMapper inviteMapper;
    private final TenantMapper tenantMapper;
    private final UserMapper userMapper;
    private final TenantService tenantService;
    private final UserRoleService userRoleService;
    private final AuthService authService;
    private final AuditService audit;
    /** 只包住「占名额 + 建号授角色 + 置用尽」的多表写；login 与 audit 在事务外。 */
    private final TransactionTemplate tx;

    public TenantInviteService(TenantInviteMapper inviteMapper, TenantMapper tenantMapper,
                               UserMapper userMapper, TenantService tenantService,
                               UserRoleService userRoleService, AuthService authService,
                               AuditService audit, PlatformTransactionManager txManager) {
        this.inviteMapper = inviteMapper;
        this.tenantMapper = tenantMapper;
        this.userMapper = userMapper;
        this.tenantService = tenantService;
        this.userRoleService = userRoleService;
        this.authService = authService;
        this.audit = audit;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * 生成邀请（租户管理员）。
     * <p>返回 {@code url} 明文 token 仅此一次；列表接口只回 prefix。
     */
    public TenantInviteLinkVo create(String roleIds, String deptId, String email,
                                     Integer maxUses, Integer expireDays) {
        String tenant = TenantContext.current();
        if (tenant == null || tenant.isBlank()){ throw new BizException("未绑定租户，无法生成邀请"); }
        requireTenant(tenant);

        int uses = resolveUses(maxUses);
        int days = resolveDays(expireDays);

        List<String> roles = splitRoles(roleIds);
        String normalizedEmail = normalizeInviteEmail(email);

        String token = SecureTokens.urlSafe(32);
        TenantInvite inv = new TenantInvite();
        inv.setTenantId(tenant);
        inv.setId(UUID.randomUUID().toString().replace("-", ""));
        inv.setTokenHash(sha256(token));
        inv.setTokenPrefix(token.substring(0, 8));
        inv.setRoleIds(roles.isEmpty() ? null : String.join(",", roles));
        inv.setDeptId(deptId == null || deptId.isBlank() ? null : deptId.trim());
        inv.setEmail(normalizedEmail);
        inv.setMaxUses(uses);
        inv.setUsedCount(0);
        inv.setExpiresAt(LocalDateTime.now().plusDays(days));
        inv.setStatus("active");
        inv.setCreatedBy(com.wenqu.ai.util.RequestUser.uid());
        inviteMapper.insert(inv);

        audit.record("[AUDIT] 生成租户邀请 租户={} 角色={} 次数={} 有效期={}天", tenant,
                inv.getRoleIds() == null ? "user" : inv.getRoleIds(), uses == 0 ? "不限" : uses, days);
        return new TenantInviteLinkVo(inv.getId(), "/join/" + token, inv.getTokenPrefix(),
                inv.getExpiresAt().toString(), uses);
    }

    private Tenant requireTenant(String tenant) {
        Tenant t = tenantMapper.selectById(tenant);
        if (t == null){ throw new BizException("租户不存在：" + tenant); }
        return t;
    }

    private static int resolveUses(Integer maxUses) {
        int uses = maxUses == null ? 1 : maxUses;
        if (uses < 0){ throw new BizException("可用次数不能为负数（0 表示不限）"); }
        if (uses > 1000){ throw new BizException("可用次数上限 1000"); }
        return uses;
    }

    private static int resolveDays(Integer expireDays) {
        int days = expireDays == null ? 7 : expireDays;
        if (days < 1 || days > 30){ throw new BizException("有效期需在 1-30 天之间"); }
        return days;
    }

    private static String normalizeInviteEmail(String email) {
        String normalizedEmail = email == null || email.isBlank() ? null : email.trim().toLowerCase();
        if (normalizedEmail != null && !normalizedEmail.contains("@")){
            throw new BizException("限定邮箱格式不正确");
        }
        return normalizedEmail;
    }

    /** 本租户的在途邀请（不返回 token 明文） */
    public List<TenantInviteRowVo> list() {
        List<TenantInvite> rows = inviteMapper.selectList(new LambdaQueryWrapper<TenantInvite>()
                .orderByDesc(TenantInvite::getCreateTime));
        List<TenantInviteRowVo> out = new ArrayList<>();
        for (TenantInvite r : rows) {
            out.add(new TenantInviteRowVo(
                    r.getId(),
                    r.getTokenPrefix(),
                    r.getRoleIds() == null ? "" : r.getRoleIds(),
                    r.getDeptId() == null ? "" : r.getDeptId(),
                    r.getEmail() == null ? "" : r.getEmail(),
                    r.getMaxUses() == null ? 1 : r.getMaxUses(),
                    r.getUsedCount() == null ? 0 : r.getUsedCount(),
                    r.getExpiresAt() == null ? "" : r.getExpiresAt().toString(),
                    effectiveStatus(r),
                    r.getCreatedBy() == null ? "" : r.getCreatedBy(),
                    r.getCreateTime() == null ? "" : r.getCreateTime().toString()));
        }
        return out;
    }

    /**
     * 在途邀请数（成员管理页概览条用）：还能用的才算在途。
     * <p>口径与 {@link #effectiveStatus} 一致——已撤销 / 已过期 / 已用尽都不算。
     */
    public long countPending() {
        long n = 0;
        for (TenantInvite r : inviteMapper.selectList(new LambdaQueryWrapper<TenantInvite>())) {
            if ("active".equals(effectiveStatus(r))){ n++; }
        }
        return n;
    }

    public void revoke(String id) {
        TenantInvite inv = inviteMapper.selectById(id);
        if (inv == null){ throw new BizException("邀请不存在或已失效"); }
        if ("revoked".equals(inv.getStatus())){ return; }
        TenantInvite patch = new TenantInvite();
        patch.setId(id);
        patch.setStatus("revoked");
        inviteMapper.updateById(patch);
        audit.record("[AUDIT] 撤销租户邀请 租户={} 邀请={}", inv.getTenantId(), id);
    }

    /** 匿名预览：只回品牌、邀请人、预选角色与有效期，不回任何 token 之外的敏感信息 */
    public JoinPreviewVo preview(String token) {
        TenantInvite inv = requireInvite(token);
        Tenant t = TenantContext.asPlatform(() -> tenantMapper.selectById(inv.getTenantId()));
        if (t == null){ throw new BizException("邀请所属租户不存在"); }
        String inviter = null;
        try {
            User u = TenantContext.asPlatform(() -> userMapper.selectById(inv.getCreatedBy()));
            if (u != null){ inviter = u.getUsername() == null || u.getUsername()
                .isBlank() ? u.getUid() : u.getUsername(); }
        } catch (Exception ignored) {
        }
        return new JoinPreviewVo(
                t.getId(),
                t.getName(),
                t.getBrandName() == null || t.getBrandName().isBlank() ? t.getName() : t.getBrandName(),
                t.getBrandLogo() == null ? "" : t.getBrandLogo(),
                t.getBrandColor() == null ? "" : t.getBrandColor(),
                inviter == null ? "" : inviter,
                splitRoles(inv.getRoleIds()),
                inv.getExpiresAt() == null ? "" : inv.getExpiresAt().toString(),
                inv.getEmail() != null && !inv.getEmail().isBlank(),
                inv.getMaxUses() == null ? 1 : inv.getMaxUses(),
                inv.getUsedCount() == null ? 0 : inv.getUsedCount());
    }

    /**
     * 接受邀请：建账号落本租户，直接签发登录令牌。
     * <p>「占名额 → 建号授角色 → 置用尽」同一事务：任一步失败整体回滚，名额自动归还
     * （不再需要补偿），也不会留下「账号建了但没角色」或「名额耗了却没账号」的中间态。
     * 登录令牌签发与审计在事务外。
     */
    public LoginVo accept(String token, String uid, String username, String password, String email) {
        TenantInvite inv = requireInvite(token);
        String u = uid == null ? "" : uid.trim();
        if (!UID.matcher(u).matches()) {
            throw new BizException("登录账号需为 1-64 位字母、数字、点、下划线或短横线");
        }
        String mail = email == null || email.isBlank() ? null : email.trim().toLowerCase();
        if (mail != null && (!mail.contains("@") || mail.contains(" ") || mail.length() > 160)) {
            throw new BizException("邮箱格式不正确");
        }
        authService.hashNewPassword(password);   // 先按平台密码策略校验，避免占完名额才发现密码不合规

        tx.executeWithoutResult(status -> {
            int claimed = inviteMapper.update(null, new LambdaUpdateWrapper<TenantInvite>()
                    .eq(TenantInvite::getId, inv.getId())
                    .eq(TenantInvite::getStatus, "active")
                    .apply("(max_uses = 0 or used_count < max_uses)")
                    .setSql("used_count = used_count + 1"));
            if (claimed == 0){ throw new BizException("该邀请已被使用完毕或已失效"); }
            createUserInTenant(u, username, password, inv, mail);
            // 用满即置 exhausted（不限次数的邀请不置）
            if (inv.getMaxUses() != null && inv.getMaxUses() > 0) {
                TenantInvite patch = new TenantInvite();
                patch.setId(inv.getId());
                patch.setStatus("exhausted");
                inviteMapper.update(patch, new LambdaUpdateWrapper<TenantInvite>()
                        .eq(TenantInvite::getId, inv.getId())
                        .eq(TenantInvite::getStatus, "active")
                        .apply("used_count >= max_uses"));
            }
        });
        audit.record("[AUDIT] 接受租户邀请 租户={} 成员={} 邀请={}", inv.getTenantId(), u, inv.getId());
        LoginVo login = authService.login(u, password);
        return new LoginVo(login.token(), login.user(), inv.getTenantId(),
                tenantService.nameOf(inv.getTenantId()));
    }

    // ==================== 内部 ====================

    private void createUserInTenant(String uid, String username, String password, TenantInvite inv, String email) {
        String name = username == null || username.isBlank() ? null : username.trim();
        // 账号标识与显示名都是平台级命名空间：跨租户唯一（用户表 uk_username / 主键 uid）
        TenantContext.asPlatform(() -> {
            if (userMapper.selectById(uid) != null) {
                throw new BizException("该登录账号在本平台内已被占用，请换一个");
            }
            if (name != null) {
                Long n = userMapper.selectCount(new LambdaQueryWrapper<User>().eq(User::getUsername, name));
                if (n != null && n > 0){ throw new BizException("该昵称已被占用，请换一个"); }
            }
            return null;
        });
        List<String> roles = splitRoles(inv.getRoleIds());
        String dept = inv.getDeptId();
        TenantContext.as(inv.getTenantId(), () -> {
            User user = new User();
            user.setUid(uid);
            user.setUsername(name);
            user.setEmail(email);
            user.setDepartmentId(dept);
            user.setStatus(1);
            user.setPasswordHash(authService.hashNewPassword(password));
            user.setLoginFailCount(0);
            // 不显式 set tenantId：插入由租户拦截器按当前绑定注入，显式写会与框架补列冲突
            userMapper.insert(user);
            List<String> rs = roles.isEmpty() ? List.of("user") : roles;
            for (String r : rs){ userRoleService.grant(uid, r, "manual"); }
            return null;
        });
        tenantService.invalidate(uid);
        com.wenqu.ai.config.UserContextInterceptor.evict(uid);
    }

    /** 按 token 取有效邀请；过期当场落库标记（列表与再次打开都显示 expired） */
    private TenantInvite requireInvite(String token) {
        if (token == null || token.isBlank() || token.length() > 128){ throw new BizException("邀请链接无效"); }
        TenantInvite inv = TenantContext.asPlatform(() -> inviteMapper.selectOne(
                new LambdaQueryWrapper<TenantInvite>().eq(TenantInvite::getTokenHash, sha256(token.trim()))));
        if (inv == null){ throw new BizException("邀请链接无效或已被撤销"); }
        String status = effectiveStatus(inv);
        if ("revoked".equals(status)){ throw new BizException("该邀请已被撤销"); }
        if ("expired".equals(status)){ throw new BizException("该邀请已过期，请联系管理员重新邀请"); }
        if ("exhausted".equals(status)){ throw new BizException("该邀请已被使用完毕"); }
        return inv;
    }

    private String effectiveStatus(TenantInvite r) {
        if (r == null){ return "expired"; }
        if ("revoked".equals(r.getStatus())){ return "revoked"; }
        if (r.getExpiresAt() != null && r.getExpiresAt().isBefore(LocalDateTime.now())){ return "expired"; }
        if (r.getMaxUses() != null && r.getMaxUses() > 0
                && r.getUsedCount() != null && r.getUsedCount() >= r.getMaxUses()) { return "exhausted"; }
        return r.getStatus() == null ? "active" : r.getStatus();
    }

    private static List<String> splitRoles(String raw) {
        if (raw == null || raw.isBlank()){ return List.of(); }
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String s : raw.split(",")) {
            String v = s == null ? "" : s.trim().toLowerCase();
            if (!v.isEmpty() && v.length() <= 40 && set.size() < 5){ set.add(v); }
        }
        return new ArrayList<>(set);
    }

    private static String sha256(String raw) {
        return Hashes.sha256Hex(raw);
    }
}
