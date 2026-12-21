package com.wenqu.ai.service.tenant;

import com.wenqu.ai.model.TenantRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.ops.MailDispatchService;

/**
 * 租户开通流程相关的邮件渲染与发送。
 *
 * <p>从 {@link TenantRequestService} 拆出，集中处理回执、驳回与工作区开通邮件的拼装与异步投递。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TenantRequestMailer {

    private final MailDispatchService mailDispatch;
    private final ConfigService configService;

    /** 邀请式开通/自动开通共用：把工作区地址、管理员账号与初始口令发给客户 */
    public boolean sendWorkspaceReady(String email, String orgName, String tenantId, String adminUid, String password) {
        if (email == null || email.isBlank()){ return false; }
        String subject = "工作区已开通：" + orgName;
        String body = "<p>你的独立工作区已经开通。</p>"
                + "<table style=\"border-collapse:collapse;font-size:13px;line-height:2\">"
                + row("工作区地址", loginUrl(tenantId))
                + row("工作区标识", tenantId)
                + row("管理员账号", adminUid)
                + (password == null || password.isBlank() ? "" : row("初始口令", password))
                + "</table>"
                + (password == null || password.isBlank()
                ? "<p>请使用你已有的密码登录；如忘记可联系平台管理员重置。</p>"
                : "<p>初始口令只出现在这封邮件里，登录后请立刻修改。</p>");
        return mailDispatch.sendTo(email, subject, mailWrap(subject, body));
    }

    public void sendAsync(String to, String subject, String html) {
        if (to == null || to.isBlank()){ return; }
        CompletableFuture.runAsync(() -> {
            try {
                mailDispatch.sendTo(to, subject, html);
            } catch (Exception e) {
                log.debug("[TENANT] 申请人邮件发送失败 to={}: {}", to, e.toString());
            }
        });
    }

    String receiptMail(TenantRequest r) {
        String subject = "已收到你的开通申请：" + r.getOrgName();
        String body = "<p>我们已收到「" + escape(r.getOrgName()) + "」的开通申请，申请编号：</p>"
                + "<p style=\"font-family:monospace;font-size:15px;background:#f6f8fa;"
                + "border:1px solid #e6e9ed;border-radius:6px;padding:10px 12px\">"
                + escape(r.getId()) + "</p>"
                + "<p>平台审核后会通过本邮箱把工作区地址与首个管理员凭据发给你。审核期间可以凭「申请编号 + 本邮箱」查询进度。</p>"
                + "<p>当前状态：<b>待审核</b></p>";
        return mailWrap(subject, body);
    }

    String rejectMail(TenantRequest r) {
        String subject = "你的开通申请未通过：" + r.getOrgName();
        String body = "<p>很抱歉，这次开通申请没有通过。</p>"
                + (r.getReviewNote() == null || r.getReviewNote().isBlank()
                ? "" : "<p>说明：" + escape(r.getReviewNote()) + "</p>")
                + "<p>你可以补充资料后重新提交；原申请编号：" + escape(r.getId()) + "</p>";
        return mailWrap(subject, body);
    }

    private String mailWrap(String title, String body) {
        return "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"></head>"
                + "<body style=\"margin:0;padding:24px;background:#f7f8fa;"
                + "font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',sans-serif\">"
                + "<div style=\"max-width:600px;margin:0 auto;background:#fff;"
                + "border:1px solid #e6e9ed;border-radius:10px;overflow:hidden\">"
                + "<div style=\"padding:20px 28px 0;color:#98a0aa;font-size:12px\">问渠 · 工作区开通</div>"
                + "<div style=\"padding:10px 28px 0;font-size:18px;font-weight:600;color:#1f2329\">"
                + escape(title) + "</div>"
                + "<div style=\"padding:12px 28px 24px;font-size:13px;line-height:1.8;color:#5f6570\">"
                + body + "</div>"
                + "<div style=\"padding:14px 28px 20px;border-top:1px solid #e6e9ed;"
                + "color:#98a0aa;font-size:11.5px;line-height:1.8\">"
                + "这封邮件由问渠租户开通流程自动发送，请勿直接回复。</div></div></body></html>";
    }

    private static String row(String k, String v) {
        return "<tr><td style=\"color:#98a0aa;padding:2px 16px 2px 0;white-space:nowrap\">" + escape(k)
                + "</td><td style=\"color:#1f2329;font-family:monospace\">" + escape(v) + "</td></tr>";
    }

    private String loginUrl(String tenantId) {
        String base = configService.get("notify.mail.webBaseUrl");
        if (base == null || base.isBlank()){ base = ""; }
        base = base.trim().replaceAll("/+$", "");
        return base + "/login" + (tenantId == null || tenantId.isBlank() ? "" : "?tenant=" + tenantId);
    }

    static String escape(String s) {
        if (s == null){ return ""; }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
