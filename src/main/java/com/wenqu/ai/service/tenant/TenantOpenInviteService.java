package com.wenqu.ai.service.tenant;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.TenantOpenInviteMapper;
import com.wenqu.ai.model.Tenant;
import com.wenqu.ai.model.TenantOpenInvite;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.service.org.NotificationService;
import com.wenqu.ai.service.org.OrgService;
import com.wenqu.ai.util.Hashes;
import com.wenqu.ai.util.SecureTokens;
import com.wenqu.ai.vo.tenant.TenantInviteLinkVo;
import com.wenqu.ai.vo.tenant.TenantOpenInviteAcceptVo;
import com.wenqu.ai.vo.tenant.TenantOpenInvitePreviewVo;
import com.wenqu.ai.vo.tenant.TenantOpenInviteRowVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 邀请式开通：平台先发一次性邀请，客户凭链接补齐信息，接受即开通。
 *
 * <p>与自助申请的审批方向相反——这一单已被平台预批准，不再进入待审队列。
 * token 只存 SHA-256；名额用 CAS 占用，两个并发请求只有一笔能开通。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantOpenInviteService {

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]{1,64}@[^@\\s]{1,190}$");
    private static final Pattern ID = Pattern.compile("^[a-z0-9][a-z0-9_-]{1,31}$");

    private final TenantOpenInviteMapper mapper;
    private final TenantService tenantService;
    private final OrgService orgService;
    private final TenantRequestService requestService;
    private final AuditService audit;
    private final RateLimitService rateLimitService;
    private final NotificationService notificationService;

    /** 开通邀请创建载荷：机构/期望标识/联系人/备注/次数/有效期。 */
    public record InviteCreate(String orgName, String desiredId, String contactName,
                               String contactEmail, String note, Integer maxUses, Integer expireDays) {
    }

    /** 平台发邀请：返回明文 token 只在这一次 */
    public TenantInviteLinkVo create(InviteCreate req) {
        String email = validateContactEmail(req.contactEmail());
        int uses = validateMaxUses(req.maxUses());
        int days = validateExpireDays(req.expireDays());
        String desired = validateDesiredId(req.desiredId());

        String token = SecureTokens.urlSafe(24);
        TenantOpenInvite inv = buildInvite(new InviteDraft(req, email, uses, days, desired, token));
        mapper.insert(inv);
        audit.record("[AUDIT] 生成开通邀请 机构={} 邮箱={} 次数={} 有效期={}天",
                inv.getOrgName(), email, uses == 0 ? "不限" : uses, days);

        return new TenantInviteLinkVo(inv.getId(), "/open/" + token, inv.getTokenPrefix(),
                inv.getExpiresAt().toString(), uses);
    }

    private static String validateContactEmail(String contactEmail) {
        String email = contactEmail == null ? "" : contactEmail.trim();
        if (email.isBlank() || !EMAIL.matcher(email).matches()) {
            throw new BizException("要填一个有效的联系邮箱（客户凭它接受邀请）");
        }
        return email;
    }

    private static int validateMaxUses(Integer maxUses) {
        int uses = maxUses == null ? 1 : maxUses;
        if (uses < 0 || uses > 100){ throw new BizException("可用次数需在 0-100 之间（0=不限）"); }
        return uses;
    }

    private static int validateExpireDays(Integer expireDays) {
        int days = expireDays == null ? 7 : expireDays;
        if (days < 1 || days > 30){ throw new BizException("有效期需在 1-30 天之间"); }
        return days;
    }

    private String validateDesiredId(String desiredId) {
        String desired = desiredId == null || desiredId.isBlank() ? null : desiredId.trim().toLowerCase();
        if (desired != null && !ID.matcher(desired).matches()) {
            throw new BizException("租户标识只能用 2-32 位小写字母、数字、- 或 _");
        }
        if (desired != null && (com.wenqu.ai.util.TenantContext.DEFAULT_TENANT.equals(desired)
                || tenantService.exists(desired))) {
            throw new BizException("这个标识已被占用，换一个或留空由客户填");
        }
        return desired;
    }

    private record InviteDraft(InviteCreate req, String email, int uses, int days, String desired,
                               String token) {
    }

    private static TenantOpenInvite buildInvite(InviteDraft draft) {
        InviteCreate req = draft.req();
        String email = draft.email();
        int uses = draft.uses();
        int days = draft.days();
        String desired = draft.desired();
        String token = draft.token();
        TenantOpenInvite inv = new TenantOpenInvite();
        inv.setId(UUID.randomUUID().toString().replace("-", ""));
        inv.setTokenHash(sha256(token));
        inv.setTokenPrefix(token.substring(0, 8));
        inv.setOrgName(trim(req.orgName(), 80));
        inv.setDesiredId(desired);
        inv.setContactName(trim(req.contactName(), 60));
        inv.setContactEmail(email.toLowerCase());
        inv.setNote(trim(req.note(), 300));
        inv.setMaxUses(uses);
        inv.setUsedCount(0);
        inv.setExpiresAt(LocalDateTime.now().plusDays(days));
        inv.setStatus("active");
        inv.setCreatedBy(com.wenqu.ai.util.RequestUser.uid());
        inv.setCreateTime(LocalDateTime.now());
        return inv;
    }

    public List<TenantOpenInviteRowVo> list() {
        List<TenantOpenInviteRowVo> out = new ArrayList<>();
        for (TenantOpenInvite i : mapper.selectList(new LambdaQueryWrapper<TenantOpenInvite>()
                .orderByDesc(TenantOpenInvite::getCreateTime))) {
            out.add(new TenantOpenInviteRowVo(
                    i.getId(),
                    i.getTokenPrefix(),
                    i.getOrgName() == null ? "" : i.getOrgName(),
                    i.getDesiredId() == null ? "" : i.getDesiredId(),
                    i.getContactName() == null ? "" : i.getContactName(),
                    i.getContactEmail(),
                    i.getNote() == null ? "" : i.getNote(),
                    i.getMaxUses() == null ? 1 : i.getMaxUses(),
                    i.getUsedCount() == null ? 0 : i.getUsedCount(),
                    i.getExpiresAt() == null ? "" : i.getExpiresAt().toString(),
                    statusOf(i),
                    i.getOpenedTenant() == null ? "" : i.getOpenedTenant(),
                    i.getCreateTime() == null ? "" : i.getCreateTime().toString()));
        }
        return out;
    }

    public void revoke(String id) {
        TenantOpenInvite i = mapper.selectById(id);
        if (i == null){ throw new BizException("邀请不存在"); }
        if ("revoked".equals(i.getStatus())){ return; }
        i.setStatus("revoked");
        mapper.updateById(i);
        audit.record("[AUDIT] 撤销开通邀请 id={} 机构={}", id, i.getOrgName());
    }

    /** 公开预览：只回预填信息，不回 token 或其它邀请 */
    public TenantOpenInvitePreviewVo preview(String token, String clientIp) {
        rateLimitService.checkRateLimit("open-invite", "ip:" + (clientIp == null
            || clientIp.isBlank() ? "unknown" : clientIp));
        TenantOpenInvite i = valid(token);
        return new TenantOpenInvitePreviewVo(
                i.getOrgName() == null ? "" : i.getOrgName(),
                i.getDesiredId() == null ? "" : i.getDesiredId(),
                i.getContactName() == null ? "" : i.getContactName(),
                i.getContactEmail(),
                i.getNote() == null ? "" : i.getNote(),
                i.getExpiresAt() == null ? "" : i.getExpiresAt().toString());
    }

    /** 接受开通邀请载荷：token/机构/期望标识/联系人/邮箱/密码/客户端 IP。 */
    public record InviteAccept(String token, String orgName, String desiredId, String contactName,
                               String email, String password, String clientIp) {
    }

    /** 客户接受邀请：建租户 + 建首位管理员（密码由客户自设），并发送工作区凭据 */
    public TenantOpenInviteAcceptVo accept(InviteAccept req) {
        String clientIp = req.clientIp();
        rateLimitService.checkRateLimit("open-invite", "ip:" + (clientIp == null
            || clientIp.isBlank() ? "unknown" : clientIp));
        TenantOpenInvite i = valid(req.token());
        String mail = normalizeEmail(req.email());
        if (!mail.equalsIgnoreCase(i.getContactEmail())) {
            throw new BizException("这个邀请限定给 " + i.getContactEmail() + "，请用该邮箱接受");
        }
        String org = resolveOrg(req.orgName(), i);
        String tid = resolveTid(req.desiredId(), i);
        if (tenantService.exists(tid)){ throw new BizException("这个标识已被占用，换一个"); }
        String password = req.password();
        if (password == null || password.length() < 6){ throw new BizException("密码至少 6 位"); }

        claimInvite(i);
        Tenant t = createTenantWithRollback(i, tid, org, req.contactName());
        String adminUid = tid + "-admin";
        com.wenqu.ai.vo.user.UserCreatedVo admin = createAdmin(org, adminUid, password, t);
        tenantService.moveMember(admin.uid(), t.getId());

        markAccepted(i, t.getId());
        audit.record("[AUDIT] 开通邀请被接受 邀请={} 租户={} 管理员={}", i.getId(), t.getId(), adminUid);
        notificationService.createForAdmins(com.wenqu.ai.model.Notification.TYPE_TENANT_APPROVED,
                "租户已通过邀请开通：" + org,
                "标识 " + t.getId() + "，首位管理员 " + adminUid + "（密码由客户设置）。",
                "tenant", t.getId());

        boolean sent = requestService.sendWorkspaceReady(mail, org, t.getId(), adminUid, null);
        return new TenantOpenInviteAcceptVo(t.getId(), adminUid, sent,
                sent ? "工作区已开通，凭据已发送到邮箱" : "工作区已开通，凭据邮件未发出，请记录账号");
    }

    private static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase();
    }

    private String resolveOrg(String orgName, TenantOpenInvite invite) {
        String org = trim(orgName, 80);
        if (org == null){ org = invite.getOrgName(); }
        if (org == null){ throw new BizException("要填机构名称"); }
        return org;
    }

    private static String resolveTid(String desiredId, TenantOpenInvite invite) {
        String tid = desiredId == null || desiredId.isBlank() ? invite.getDesiredId() : desiredId.trim().toLowerCase();
        if (tid == null || tid.isBlank()){ throw new BizException("要给工作区起一个标识"); }
        if (!ID.matcher(tid).matches()) {
            throw new BizException("工作区标识只能用 2-32 位小写字母、数字、- 或 _");
        }
        return tid;
    }

    private void claimInvite(TenantOpenInvite invite) {
        int claimed = mapper.update(null, new LambdaUpdateWrapper<TenantOpenInvite>()
                .eq(TenantOpenInvite::getId, invite.getId())
                .eq(TenantOpenInvite::getStatus, "active")
                .apply("(max_uses = 0 or used_count < max_uses)")
                .setSql("used_count = used_count + 1"));
        if (claimed == 0){ throw new BizException("这个邀请已被使用或已失效"); }
    }

    private Tenant createTenantWithRollback(TenantOpenInvite invite, String tid, String org, String contactName) {
        try {
            return tenantService.create(new TenantService.TenantCreateCmd(
                    tid, org, trim(contactName, 60) == null
                            ? invite.getContactName() : contactName,
                    "由开通邀请接受生成（邀请 " + invite.getId() + "）", "standard", null));
        } catch (Exception e) {
            mapper.update(null, new LambdaUpdateWrapper<TenantOpenInvite>()
                    .eq(TenantOpenInvite::getId, invite.getId())
                    .setSql("used_count = GREATEST(used_count - 1, 0)"));
            throw e;
        }
    }

    private com.wenqu.ai.vo.user.UserCreatedVo createAdmin(String org, String adminUid, String password, Tenant t) {
        try {
            return orgService.createUser(adminUid,
                    (org) + " 管理员", null, java.util.List.of("admin"), password);
        } catch (Exception e) {
            throw new BizException("工作区「" + t.getId() + "」已创建，但管理员账号没建成（" + e.getMessage()
                    + "）。请联系平台管理员处理，不要重复接受邀请。");
        }
    }

    private void markAccepted(TenantOpenInvite invite, String openedTenant) {
        invite.setOpenedTenant(openedTenant);
        int used = (invite.getUsedCount() == null ? 0 : invite.getUsedCount()) + 1;
        invite.setUsedCount(used);
        boolean exhausted = invite.getMaxUses() != null && invite.getMaxUses() > 0 && used >= invite.getMaxUses();
        invite.setStatus(exhausted ? "exhausted" : "active");
        mapper.updateById(invite);
    }

    private TenantOpenInvite valid(String token) {
        String t = token == null ? "" : token.trim();
        if (t.isBlank()){ throw new BizException("邀请链接不完整"); }
        TenantOpenInvite i = mapper.selectOne(new LambdaQueryWrapper<TenantOpenInvite>()
                .eq(TenantOpenInvite::getTokenHash, sha256(t)));
        if (i == null){ throw new BizException("邀请链接无效或已被撤销"); }
        String status = statusOf(i);
        if (!"active".equals(status)) {
            throw new BizException( switch (status) {
                case "expired" -> "邀请已过期，请联系平台管理员重新发送";
                case "exhausted" -> "邀请已被使用，请联系平台管理员";
                case "revoked" -> "邀请已被撤销，请联系平台管理员";
                default -> "邀请当前不可用";
            });
        }
        return i;
    }

    private static String statusOf(TenantOpenInvite i) {
        if ("revoked".equals(i.getStatus())){ return "revoked"; }
        if (i.getExpiresAt() != null && i.getExpiresAt().isBefore(LocalDateTime.now())){ return "expired"; }
        if (i.getMaxUses() != null && i.getMaxUses() > 0
                && i.getUsedCount() != null && i.getUsedCount() >= i.getMaxUses()) { return "exhausted"; }
        return "active";
    }

    private static String sha256(String s) {
        return Hashes.sha256Hex(s);
    }

    private static String trim(String v, int max) {
        if (v == null){ return null; }
        String s = v.trim();
        if (s.isEmpty()){ return null; }
        if (s.length() > max){ throw new BizException("内容过长（上限 " + max + " 字）"); }
        return s;
    }
}
