package com.wenqu.ai.service.tenant;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.TenantRequestMapper;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.TenantRequest;
import com.wenqu.ai.vo.tenant.TenantApplyResultVo;
import com.wenqu.ai.vo.tenant.TenantApproveResultVo;
import com.wenqu.ai.vo.tenant.TenantAvailabilityVo;
import com.wenqu.ai.vo.tenant.TenantDeliverResultVo;
import com.wenqu.ai.vo.tenant.TenantRequestRowVo;
import com.wenqu.ai.vo.tenant.TenantRequestStatusVo;
import com.wenqu.ai.vo.tenant.TenantResubmitPreviewVo;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.service.org.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 租户自助开通：公开入口收申请，平台级管理员批准后才真的开租户。
 *
 * <p><b>为什么留一道人工闸</b>：开通租户会连带建出首位管理员账号，而管理员能看本租户全部成员与数据。
 * 无人审批就自动放行，等于把「谁能在这个平台上开一家客户」交给互联网。
 * 所以自助的部分是<b>提交与材料</b>，批准的部分仍然是人；只有平台显式开启域名白名单时，
 * 命中白名单的申请才会自动开通（默认关闭）。
 *
 * <p><b>批准时顺手建首位管理员</b>：只建租户不建账号，申请人登录后一无所有，
 * 还得让平台管理员再手工补一次账号——两趟流程迟早会漏掉第二趟。
 * 口令随机生成、只在这次操作的结果里出现一次（库里只有哈希），要求首次登录后自行改密。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantRequestService {

    /** 与 TenantService 同一形态：租户标识直接作为行内 tenant_id 的取值 */
    private static final Pattern ID = Pattern.compile("^[a-z0-9][a-z0-9_-]{1,31}$");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]{1,64}@[^@\\s]{1,190}$");
    private static final Pattern DOMAIN = Pattern.compile("^[a-z0-9]([a-z0-9.-]{1,188})[a-z0-9]$");
    private static final List<String> SCALES = List.of("1-50", "51-200", "201-1000", "1000+");

    private final TenantRequestMapper mapper;
    private final TenantService tenantService;
    private final RateLimitService rateLimitService;
    private final AuditService audit;
    private final NotificationService notificationService;
    private final TenantRequestMailer mailer;
    private final TenantRequestMaterials materials;
    private final TenantRequestLifecycle lifecycle;

    /** 开通申请载荷：机构/标识/联系人/邮箱/用途/规模/域名/SSO/材料/重提来源/IP。 */
    public record ApplyReq(String orgName, String desiredId, String contactName, String contactEmail,
                           String purpose, String scale, String domain, Integer ssoRequested,
                           String materials, String resubmitOf, String clientIp) {
    }

    /** 归一化后的申请表单字段（校验通过后供落库与通知使用）。 */
    private record ApplyForm(String org, String name, String email, String desired, String why,
                             String scale, String domain, String materials, String resubmit) {
    }

    /** 公开入口：提交一份开通申请 */
    public TenantApplyResultVo apply(ApplyReq req) {
        String clientIp = req.clientIp();
        rateLimitService.checkRateLimit("apply", "ip:" + (clientIp == null
            || clientIp.isBlank() ? "unknown" : clientIp));
        ApplyForm form = normalizeApply(req);
        if (pendingOn(form.org(), form.email())) {
            throw new BizException("同名机构或这个邮箱已有待审申请，请等处理结果");
        }

        TenantRequest r = buildRequest(req, form);
        mapper.insert(r);

        audit.record("[AUDIT] 租户开通申请 机构={} 邮箱={} 期望标识={} 域名={} 规模={}",
                form.org(), form.email(), form.desired() == null ? "（未填）" : form.desired(),
                form.domain() == null ? "（未填）" : form.domain(),
                form.scale() == null ? "（未填）" : form.scale());
        boolean autoHit = lifecycle.autoApproveHit(form.domain(), form.email());
        if (!autoHit) {
            notifySubmitted(r, form);
        }

        // 回执邮件：不阻塞提交；失败只留日志，申请人仍可凭编号查进度
        mailer.sendAsync(form.email(), "已收到你的开通申请：" + form.org(), mailer.receiptMail(r));

        // 域名白名单自动开通：默认关闭，命中才走；开通失败退回待审，不把错误抛给申请人
        if (autoHit) {
            TenantApplyResultVo autoResult = lifecycle.autoApprove(r, form.email());
            if (autoResult != null) {
                return autoResult;
            }
        }

        return new TenantApplyResultVo(r.getId(), r.getStatus(), false, null, null, null);
    }

    private ApplyForm normalizeApply(ApplyReq req) {
        String org = require(req.orgName(), "要填机构名称", 80);
        String name = trimTo(req.contactName(), 60);
        String email = trimTo(req.contactEmail(), 160);
        if (email == null || !EMAIL.matcher(email).matches()) {
            throw new BizException("联系邮箱格式不对（开通结果会发到这里登记的联系人）");
        }
        String desired = trimTo(req.desiredId(), 32);
        if (desired != null) {
            desired = desired.toLowerCase();
            if (!ID.matcher(desired).matches()) {
                throw new BizException("租户标识只能用 2-32 位小写字母、数字、- 或 _，且以字母或数字开头");
            }
            if (com.wenqu.ai.util.TenantContext.DEFAULT_TENANT.equals(desired) || tenantService.exists(desired)) {
                throw new BizException("这个标识已经被占用，换一个或留空由平台管理员定");
            }
        }
        String why = require(req.purpose(), "要说一句打算用它做什么（审批要看这条）", 500);
        String scaleValue = normalizeScale(req.scale());
        String domainValue = normalizeDomain(req.domain());
        String materialJson = materials.normalize(req.materials());
        String resubmit = trimTo(req.resubmitOf(), 50);
        return new ApplyForm(org, name, email, desired, why, scaleValue, domainValue, materialJson, resubmit);
    }

    private static TenantRequest buildRequest(ApplyReq req, ApplyForm form) {
        TenantRequest r = new TenantRequest();
        r.setOrgName(form.org());
        r.setDesiredId(form.desired());
        r.setContactName(form.name());
        r.setContactEmail(form.email());
        r.setPurpose(form.why());
        r.setScale(form.scale());
        r.setDomain(form.domain());
        r.setSsoRequested(req.ssoRequested() != null && req.ssoRequested() == 1 ? 1 : 0);
        r.setMaterials(form.materials());
        r.setResubmitOf(form.resubmit());
        r.setStatus(TenantRequestStatus.PENDING);
        r.setCreateTime(LocalDateTime.now());
        r.setUpdateTime(r.getCreateTime());
        return r;
    }

    private void notifySubmitted(TenantRequest r, ApplyForm form) {
        notificationService.createForSuperadmins(Notification.TYPE_TENANT_REQUEST,
                "新的租户开通申请：" + form.org(),
                "联系人 " + (form.name() == null ? "（未填）" : form.name()) + "（" + form.email() + "），期望标识 "
                        + (form.desired() == null ? "（未填）" : form.desired()) + "。规模 "
                        + (form.scale() == null ? "（未填）" : form.scale()) + "。用途：" + form.why()
                        + "。请到「租户与开通 → 开通申请」处理。",
                "tenant-request", r.getId());
    }

    private boolean pendingOn(String org, String email) {
        Long n = mapper.selectCount(new LambdaQueryWrapper<TenantRequest>()
                .eq(TenantRequest::getStatus, TenantRequestStatus.PENDING)
                .and(w -> w.eq(TenantRequest::getOrgName, org).or().eq(TenantRequest::getContactEmail, email)));
        return n != null && n > 0;
    }

    public List<TenantRequestRowVo> list(String status) {
        LambdaQueryWrapper<TenantRequest> q = new LambdaQueryWrapper<TenantRequest>()
                .orderByDesc(TenantRequest::getCreateTime);
        if (status != null && !status.isBlank()) {
            q.eq(TenantRequest::getStatus, status.trim().toLowerCase());
        }
        List<TenantRequestRowVo> out = new ArrayList<>();
        for (TenantRequest r : mapper.selectList(q)) {
            out.add(toView(r));
        }
        return out;
    }

    public long pendingCount() {
        try {
            Long n = mapper.selectCount(new LambdaQueryWrapper<TenantRequest>()
                .eq(TenantRequest::getStatus, TenantRequestStatus.PENDING));
            return n == null ? 0 : n;
        } catch (Exception e) {
            log.warn("[TENANT] 待审申请计数失败（角标按 0 显示，不影响申请本身）: {}", e.getMessage());
            return 0;
        }
    }

    // ==================== 公开查询：标识可用性 / 申请进度 / 重提预填 ====================

    /** 标识可用性（公开、限流）：只返回「能不能用」与原因，不暴露任何租户数据 */
    public TenantAvailabilityVo availability(String desiredId, String clientIp) {
        rateLimitService.checkRateLimit("apply-check", "ip:" + (clientIp == null
            || clientIp.isBlank() ? "unknown" : clientIp));
        String id = trimTo(desiredId, 32);
        if (id == null) {
            return new TenantAvailabilityVo(false, "请先填写工作区标识", null);
        }
        id = id.toLowerCase();
        if (!ID.matcher(id).matches()) {
            return new TenantAvailabilityVo(false, "只能用 2–32 位小写字母、数字、- 或 _，且以字母或数字开头", null);
        }
        if (com.wenqu.ai.util.TenantContext.DEFAULT_TENANT.equals(id)) {
            return new TenantAvailabilityVo(false, "default 是平台保留标识，请换一个", null);
        }
        if (tenantService.exists(id)) {
            return new TenantAvailabilityVo(false, "这个标识已被占用", suggestions(id));
        }
        return new TenantAvailabilityVo(true, id + " 可用", null);
    }

    /** 申请人凭「编号 + 邮箱」查询进度；不匹配时统一文案，避免枚举 */
    public TenantRequestStatusVo publicStatus(String id, String email, String clientIp) {
        rateLimitService.checkRateLimit("apply-status", "ip:" + (clientIp == null
            || clientIp.isBlank() ? "unknown" : clientIp));
        TenantRequest r = match(id, email);
        return toPublicView(r);
    }

    /** 驳回后重新申请：带回原单已填信息（仍需重新提交，不自动复活） */
    public TenantResubmitPreviewVo resubmitPreview(String id, String email, String clientIp) {
        rateLimitService.checkRateLimit("apply-status", "ip:" + (clientIp == null
            || clientIp.isBlank() ? "unknown" : clientIp));
        TenantRequest r = match(id, email);
        if (!TenantRequestStatus.REJECTED.equals(r.getStatus())) {
            throw new BizException("只有已驳回的申请可以重新提交");
        }
        return new TenantResubmitPreviewVo(
                r.getId(),
                r.getOrgName(),
                r.getDesiredId(),
                r.getStatus(),
                r.getContactName(),
                r.getContactEmail(),
                r.getPurpose(),
                r.getScale(),
                r.getDomain(),
                r.getSsoRequested(),
                materials.signed(r.getMaterials()),
                r.getReviewNote());
    }

    private TenantRequest match(String id, String email) {
        String rid = trimTo(id, 50);
        String mail = trimTo(email, 160);
        if (rid == null || mail == null){ throw new BizException("要同时填申请编号与提交时的邮箱"); }
        TenantRequest r = mapper.selectById(rid);
        if (r == null || !mail.equalsIgnoreCase(r.getContactEmail())) {
            throw new BizException("没有匹配的申请，请核对编号与邮箱");
        }
        return r;
    }

    // ==================== 批准 / 驳回 / 交付 ====================

    /**
     * 批准：开租户 + 建首位管理员账号。返回的口令<b>只在这一次</b>出现（库里只有哈希，事后查不到）。
     *
     * @param tenantId 批准人最终定的标识（申请里填了就先按它来，空着必须在这里给）
     */
    public TenantApproveResultVo approve(String id, String reviewer, String tenantId) {
        return lifecycle.approve(id, reviewer, tenantId);
    }

    public TenantRequestRowVo reject(String id, String reviewer, String note) {
        TenantRequest r = requirePending(id);
        r.setStatus(TenantRequestStatus.REJECTED);
        r.setReviewer(reviewer);
        r.setReviewNote(trimTo(note, 500));
        r.setReviewedAt(LocalDateTime.now());
        r.setUpdateTime(LocalDateTime.now());
        mapper.updateById(r);
        audit.record("[AUDIT] 租户开通申请驳回 申请={} 审批人={} 说明={}", id, reviewer, r.getReviewNote());
        mailer.sendAsync(r.getContactEmail(), "你的开通申请未通过：" + r.getOrgName(), mailer.rejectMail(r));
        return toView(r);
    }

    /**
     * 交付：重发凭据邮件（reset=false 只提醒，不含口令）或重置首位管理员口令后重发（reset=true）。
     * 明文口令不落库，所以「重发原件」在密码学上做不到——遗失只能重置。
     */
    public TenantDeliverResultVo deliver(String id, boolean resetPassword) {
        return lifecycle.deliver(id, resetPassword);
    }

    private TenantRequest requirePending(String id) {
        TenantRequest r = mapper.selectById(id);
        if (r == null){ throw new BizException("申请单不存在"); }
        if (!TenantRequestStatus.PENDING.equals(r.getStatus())) {
            throw new BizException("这一单已经处理过了（当前状态：" + statusLabel(r.getStatus()) + "），不重复处理");
        }
        return r;
    }

    // ==================== 邮件 ====================

    /** 邀请式开通/自动开通共用：把工作区地址、管理员账号与初始口令发给客户 */
    public boolean sendWorkspaceReady(String email, String orgName, String tenantId, String adminUid, String password) {
        return mailer.sendWorkspaceReady(email, orgName, tenantId, adminUid, password);
    }

    // ==================== 自动开通 / SLA ====================

    /** 每天 9 点催办：待审超过 24 小时且 24 小时内未提醒过的申请，汇总一条通知给平台管理员 */
    @Scheduled(cron = "0 0 9 * * *")
    public void slaReminder() {
        try {
            LocalDateTime now = LocalDateTime.now();
            List<TenantRequest> rows = mapper.selectList(new LambdaQueryWrapper<TenantRequest>()
                    .eq(TenantRequest::getStatus, TenantRequestStatus.PENDING)
                    .lt(TenantRequest::getCreateTime, now.minusHours(24))
                    .and(w -> w.isNull(TenantRequest::getRemindedAt)
                            .or().lt(TenantRequest::getRemindedAt, now.minusHours(24))));
            if (rows == null || rows.isEmpty()){ return; }
            long oldest = rows.stream().map(TenantRequest::getCreateTime).filter(java.util.Objects::nonNull)
                    .mapToLong(t -> Duration.between(t, now).toHours()).max().orElse(0);
            notificationService.createForSuperadmins(Notification.TYPE_TENANT_REQUEST,
                    "有 " + rows.size() + " 条开通申请等待超过 24 小时",
                    "最久已等待 " + oldest + " 小时。请到「租户与开通 → 开通申请」处理。",
                    "tenant-request", "sla");
            for (TenantRequest r : rows) {
                r.setRemindedAt(now);
                mapper.updateById(r);
            }
            audit.record("[AUDIT] 租户申请 SLA 催办 数量={} 最久={}小时", rows.size(), oldest);
        } catch (Exception e) {
            log.warn("[TENANT] SLA 催办失败（不影响申请本身）: {}", e.toString());
        }
    }

    // ==================== 视图 ====================

    private TenantRequestRowVo toView(TenantRequest r) {
        return new TenantRequestRowVo(
                r.getId(),
                r.getOrgName(),
                r.getDesiredId(),
                r.getContactName(),
                r.getContactEmail(),
                r.getPurpose(),
                r.getScale(),
                r.getDomain(),
                r.getSsoRequested() != null && r.getSsoRequested() == 1,
                materials.signed(r.getMaterials()),
                r.getResubmitOf(),
                r.getStatus(),
                statusLabel(r.getStatus()),
                r.getOpenedTenant(),
                r.getAdminUid(),
                r.getReviewer(),
                r.getReviewNote(),
                r.getCreateTime(),
                r.getReviewedAt(),
                r.getDeliveredAt(),
                r.getCreateTime() == null ? 0
                        : Math.max(0, Duration.between(r.getCreateTime(), LocalDateTime.now()).toHours()));
    }

    private TenantRequestStatusVo toPublicView(TenantRequest r) {
        return new TenantRequestStatusVo(
                r.getId(),
                r.getOrgName(),
                r.getDesiredId(),
                r.getStatus(),
                statusLabel(r.getStatus()),
                r.getReviewNote(),
                r.getOpenedTenant(),
                r.getCreateTime(),
                r.getReviewedAt(),
                r.getDeliveredAt());
    }

    private static String statusLabel(String s) {
        return switch (s == null ? "" : s) {
            case TenantRequestStatus.PENDING -> "待审";
            case TenantRequestStatus.APPROVED -> "已开通";
            case TenantRequestStatus.REJECTED -> "已驳回";
            default -> s;
        };
    }

    private static String normalizeScale(String scale) {
        if (scale == null || scale.isBlank()){ return null; }
        String s = scale.trim();
        if (!SCALES.contains(s)){ throw new BizException("团队规模只能选：" + String.join(" / ", SCALES)); }
        return s;
    }

    private static String normalizeDomain(String domain) {
        if (domain == null || domain.isBlank()){ return null; }
        String d = domain.trim().toLowerCase()
                .replaceFirst("^https?://", "")
                .replaceFirst("^www\\.", "");
        int slash = d.indexOf('/');
        if (slash >= 0){ d = d.substring(0, slash); }
        if (!DOMAIN.matcher(d).matches() || !d.contains(".")) {
            throw new BizException("域名格式不对，例如 company.com");
        }
        return d;
    }

    private static List<String> suggestions(String id) {
        List<String> out = new ArrayList<>();
        for (int i = 2; i <= 3; i++) {
            String cand = id.length() > 28 ? id.substring(0, 28) + "-" + i : id + "-" + i;
            out.add(cand);
        }
        return out;
    }

    private static String require(String v, String msg, int max) {
        String s = trimTo(v, max);
        if (s == null){ throw new BizException(msg); }
        return s;
    }

    private static String trimTo(String v, int max) {
        if (v == null){ return null; }
        String s = v.trim();
        if (s.isEmpty()){ return null; }
        if (s.length() > max){ throw new BizException("内容过长（上限 " + max + " 字）"); }
        return s;
    }

}
