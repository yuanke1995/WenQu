package com.wenqu.ai.service.ops;

import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.MailDelivery;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.User;
import com.wenqu.ai.service.org.NotificationService;
import com.wenqu.ai.service.user.UserRoleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 邮件重试耗尽后给管理员发站内告警（独立成 bean，避免 NotificationService ↔ MailDispatchService 构造循环）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public final class MailAdminAlerter {

    /** 耗尽通知：延迟获取，避免 NotificationService ↔ MailDispatchService 构造循环 */
    private final ObjectProvider<NotificationService> notificationProvider;
    private final UserMapper userMapper;
    private final UserRoleService userRoleService;

    void notifyAdmin(MailDelivery d, String err) {
        try {
            NotificationService ns = notificationProvider.getIfAvailable();
            if (ns == null){ return; }
            List<String> admins = com.wenqu.ai.util.TenantContext.asPlatform(() -> {
                List<String> out = new ArrayList<>();
                for (User u : userMapper.selectList(null)) {
                    if (userRoleService.isAdmin(u.getUid())){ out.add(u.getUid()); }
                }
                return out;
            });
            for (String uid : admins) {
                ns.create(new NotificationService.NotifyCmd(uid, Notification.TYPE_OPS_ALERT,
                        "邮件外发失败：重试已耗尽",
                        "收件人 " + d.getToAddr() + " · " + MailDispatchService.trunc(err, 200),
                        "settings", "notify-mail", null, null));
            }
        } catch (Exception e) {
            log.debug("[MAIL] 耗尽通知管理员失败: {}", e.toString());
        }
    }
}
