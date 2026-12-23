package com.wenqu.ai.service.tenant;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigKeys;
import com.wenqu.ai.mapper.TenantRequestMapper;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.Tenant;
import com.wenqu.ai.model.TenantRequest;
import com.wenqu.ai.vo.tenant.TenantApplyResultVo;
import com.wenqu.ai.vo.tenant.TenantApproveResultVo;
import com.wenqu.ai.vo.tenant.TenantDeliverResultVo;
import com.wenqu.ai.vo.user.UserCreatedVo;
import com.wenqu.ai.service.auth.AuthService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.org.NotificationService;
import com.wenqu.ai.service.org.OrgService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 租户开通申请的生命周期操作：批准、交付、自动开通与转待审。
 *
 * <p>从 {@link TenantRequestService} 拆出，避免申请入口类同时承担表单校验、审批编排与口令生成。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TenantRequestLifecycle {

    /** 与 TenantService 同一形态：租户标识直接作为行内 tenant_id 的取值 */
    private static final Pattern ID = Pattern.compile("^[a-z0-9][a-z0-9_-]{1,31}$");
    private static final String ALPHABET = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final TenantRequestMapper mapper;
    private final TenantService tenantService;
    private final OrgService orgService;
    private final AuditService audit;
    private final NotificationService notificationService;
    private final TenantRequestMailer mailer;
    private final ConfigService configService;
    private final AuthService authService;

    /** 开通编排内部结果（不直接出参）。 */
    private record ProvisionVo(String tenantId, String adminUid, String password,
                               String tenantName, String adminName) {
    }

    /**
     * 批准：开租户 + 建首位管理员账号。返回的口令<b>只在这一次</b>出现（库里只有哈希，事后查不到）。
     *
     * @param tenantId 批准人最终定的标识（申请里填了就先按它来，空着必须在这里给）
     */
    public TenantApproveResultVo approve(String id, String reviewer, String tenantId) {
        TenantRequest r = requirePending(id);
        ProvisionVo delivery = provision(r, reviewer, tenantId, "standard");
        boolean sent = deliverMail(r, delivery.tenantId(), delivery.adminUid(), delivery.password());
        if (sent) {
            r.setDeliveredAt(LocalDateTime.now());
            mapper.updateById(r);
        }
        return new TenantApproveResultVo(
                delivery.tenantId(),
                delivery.adminUid(),
                delivery.password(),
                delivery.tenantName(),
                delivery.adminName(),
                sent,
                r.getContactEmail(),
                sent
                        ? "已发送到申请人邮箱；口令只显示这一次，请要求对方首次登录后立刻改密。"
                        : "邮件未发出（SMTP 未配置或发送失败），请复制凭据交给申请人；口令只显示这一次。");
    }

    /**
     * 交付：重发凭据邮件（reset=false 只提醒，不含口令）或重置首位管理员口令后重发（reset=true）。
     * 明文口令不落库，所以「重发原件」在密码学上做不到——遗失只能重置。
     */
    public TenantDeliverResultVo deliver(String id, boolean resetPassword) {
        TenantRequest r = mapper.selectById(id);
        if (r == null){ throw new BizException("申请单不存在"); }
        if (!TenantRequestStatus.APPROVED.equals(r.getStatus()) || r.getOpenedTenant() == null) {
            throw new BizException("这一单还未开通，不能交付凭据");
        }
        String adminUid = r.getAdminUid() == null || r.getAdminUid().isBlank()
                ? r.getOpenedTenant() + "-admin" : r.getAdminUid();
        String tenantName = tenantService.nameOf(r.getOpenedTenant());
        String password = null;
        if (resetPassword) {
            password = randomPassword();
            authService.resetPassword(adminUid, password);
            audit.record("[AUDIT] 重置首位管理员口令 申请={} 租户={} 管理员={}",
                    r.getId(), r.getOpenedTenant(), adminUid);
        }
        boolean sent = deliverMail(r, r.getOpenedTenant(), adminUid, null);
        if (sent) {
            r.setDeliveredAt(LocalDateTime.now());
            r.setUpdateTime(LocalDateTime.now());
            mapper.updateById(r);
        }
        return new TenantDeliverResultVo(
                r.getOpenedTenant(),
                adminUid,
                tenantName,
                password,
                sent,
                r.getContactEmail(),
                resetPassword,
                resetPassword
                        ? "已重置口令并发送到申请人邮箱；旧口令立即失效。"
                        : "已重发凭据提醒；未重置口令（明文不落库，遗失请选择重置）。");
    }

    /** 域名白名单是否命中（自动开通前置判断）。 */
    boolean autoApproveHit(String domain, String email) {
        if (!configService.getBoolean(ConfigKeys.TENANT_AUTO_APPROVE_ENABLED, false)){ return false; }
        String raw = configService.get("tenant.autoApprove.domains");
        if (raw == null || raw.isBlank()){ return false; }
        String candidate = domain;
        if (candidate == null || candidate.isBlank()) {
            int at = email == null ? -1 : email.indexOf('@');
            candidate = at < 0 ? null : email.substring(at + 1).toLowerCase();
        }
        if (candidate == null){ return false; }
        for (String d : raw.split(",")) {
            if (d.trim().equalsIgnoreCase(candidate)){ return true; }
        }
        return false;
    }

    /**
     * 命中域名白名单后自动开通：开通失败退回待审，不把错误抛给申请人。
     *
     * @return 自动开通成功时的结果；失败返回 null（由调用方按待审状态回执）
     */
    TenantApplyResultVo autoApprove(TenantRequest r, String email) {
        try {
            ProvisionVo delivery = provision(r, "自动开通（域名白名单）", null, "trial");
            boolean sent = deliverMail(r, delivery.tenantId(), delivery.adminUid(), delivery.password());
            if (sent) {
                r.setDeliveredAt(LocalDateTime.now());
                mapper.updateById(r);
            }
            return new TenantApplyResultVo(r.getId(), TenantRequestStatus.APPROVED, true, delivery.tenantId(), sent,
                    sent
                            ? "已自动开通，工作区地址与管理员凭据已发送到 " + email
                            : "已自动开通，但凭据邮件未发出，请联系平台管理员");
        } catch (Exception e) {
            log.warn("[TENANT] 自动开通失败，申请退回待审 id={}: {}", r.getId(), e.toString());
            audit.record("[AUDIT] 自动开通失败转待审 申请={} 原因={}", r.getId(), e.getMessage());
            return null;
        }
    }

    private TenantRequest requirePending(String id) {
        TenantRequest r = mapper.selectById(id);
        if (r == null){ throw new BizException("申请单不存在"); }
        if (!TenantRequestStatus.PENDING.equals(r.getStatus())) {
            throw new BizException("这一单已经处理过了（当前状态：" + statusLabel(r.getStatus()) + "），不重复处理");
        }
        return r;
    }

    /** 开租户 + 建管理员 + 落审批结果（自动开通与人工批准共用） */
    private ProvisionVo provision(TenantRequest r, String reviewer, String tenantId, String plan) {
        String tid = tenantId == null || tenantId.isBlank() ? r.getDesiredId() : tenantId.trim().toLowerCase();
        if (tid == null || tid.isBlank()) {
            tid = resolveTenantId(r);
        }
        if (!ID.matcher(tid).matches()) {
            throw new BizException("租户标识只能用 2-32 位小写字母、数字、- 或 _，且以字母或数字开头");
        }
        if (tenantService.exists(tid)) {
            throw new BizException("租户「" + tid + "」已存在，换一个标识再批准");
        }
        Tenant t = tenantService.create(new TenantService.TenantCreateCmd(
                tid, r.getOrgName(), r.getContactName(),
                "由开通申请批准生成（申请单 " + r.getId() + "）", plan, r.getDomain()));
        if (r.getSsoRequested() != null && r.getSsoRequested() == 1) {
            tenantService.markSsoRequested(t.getId());
        }

        String adminUid = tid + "-admin";
        String password = randomPassword();
        UserCreatedVo admin;
        try {
            admin = orgService.createUser(adminUid,
                    (r.getContactName() == null || r.getContactName()
                        .isBlank() ? r.getOrgName() : r.getContactName()) + " 管理员",
                    null, List.of("admin"), password);
        } catch (Exception e) {
            // 租户已开出来，账号没建成：把两件事分开说清楚，别让人以为整单失败了去重复批准
            r.setStatus(TenantRequestStatus.APPROVED);
            r.setOpenedTenant(t.getId());
            r.setReviewer(reviewer);
            r.setReviewedAt(LocalDateTime.now());
            r.setUpdateTime(LocalDateTime.now());
            mapper.updateById(r);
            audit.record("[AUDIT] 租户开通申请批准但首位管理员建号失败 申请={} 租户={} 原因={}",
                    r.getId(), t.getId(), e.getMessage());
            throw new BizException("租户「" + t.getId() + "」已开通，但首位管理员账号没建成（" + e.getMessage()
                    + "）。请到「成员管理」手工建号，别重复批准这一单。");
        }
        // 建号时落在批准人自己的租户（superadmin 走平台视图，插入按默认值落 default），
        // 这里显式把它挪进新租户——与界面上「先建成员再改归属」同一条路，不另开第二套写法
        tenantService.moveMember(admin.uid(), t.getId());

        r.setStatus(TenantRequestStatus.APPROVED);
        r.setOpenedTenant(t.getId());
        r.setAdminUid(admin.uid());
        r.setReviewer(reviewer);
        r.setReviewedAt(LocalDateTime.now());
        r.setUpdateTime(LocalDateTime.now());
        mapper.updateById(r);
        audit.record("[AUDIT] 租户开通申请批准 申请={} 租户={} 首位管理员={} 审批人={}",
                r.getId(), t.getId(), admin.uid(), reviewer);
        notificationService.createForAdmins(Notification.TYPE_TENANT_APPROVED,
                "租户已开通：" + r.getOrgName(),
                "标识 " + t.getId() + "，首位管理员 " + admin.uid()
                        + "。交付凭据请到「租户与开通」查看或重发，本平台不保存明文口令。",
                "tenant", t.getId());

        return new ProvisionVo(t.getId(), admin.uid(), password, t.getName(), admin.username());
    }

    /** 自动开通兜底标识：期望标识 → 域名首段 → org + 随机后缀 */
    private String resolveTenantId(TenantRequest r) {
        String base = r.getDesiredId();
        if (base == null || base.isBlank()) {
            String d = r.getDomain();
            if (d == null || d.isBlank()) {
                int at = r.getContactEmail() == null ? -1 : r.getContactEmail().indexOf('@');
                d = at < 0 ? null : r.getContactEmail().substring(at + 1);
            }
            if (d != null){ base = d.split("\\.")[0]; }
        }
        if (base == null || base.isBlank()){ base = "tenant"; }
        base = base.toLowerCase().replaceAll("[^a-z0-9_-]", "");
        if (base.length() < 2){ base = "tenant"; }
        if (base.length() > 28){ base = base.substring(0, 28); }
        String candidate = base;
        for (int i = 2; i < 10 && tenantService.exists(candidate); i++) {
            candidate = base + "-" + i;
        }
        return candidate;
    }

    private boolean deliverMail(TenantRequest r, String tenantId, String adminUid, String password) {
        if (r.getContactEmail() == null || r.getContactEmail().isBlank()){ return false; }
        return mailer.sendWorkspaceReady(r.getContactEmail(), r.getOrgName(), tenantId, adminUid, password);
    }

    private static String statusLabel(String s) {
        return switch (s == null ? "" : s) {
            case TenantRequestStatus.PENDING -> "待审";
            case TenantRequestStatus.APPROVED -> "已开通";
            case TenantRequestStatus.REJECTED -> "已驳回";
            default -> s;
        };
    }

    /** 随机口令：去掉易混字符（1/l/I/0/O），长度 14 */
    private static String randomPassword() {
        StringBuilder sb = new StringBuilder(14);
        for (int i = 0; i < 14; i++) {
            sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }
}
