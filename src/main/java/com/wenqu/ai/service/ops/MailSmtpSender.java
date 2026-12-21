package com.wenqu.ai.service.ops;

import java.nio.charset.StandardCharsets;
import java.util.Properties;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import com.wenqu.ai.service.config.ConfigCryptoService;
import com.wenqu.ai.service.config.ConfigService;
import lombok.extern.slf4j.Slf4j;

/**
 * SMTP 配置加载与实际发信（从 {@link MailDispatchService} 抽出的传输层）。
 */
@Slf4j
final class MailSmtpSender {

    /** SMTP 口令：键名以 Password 结尾 → ConfigService 自动 RSA 加密入库、快照脱敏 */
    private static final String PASSWORD_KEY = "notify.mail.smtpPassword";

    private final ConfigService configService;
    private final ConfigCryptoService crypto;

    MailSmtpSender(ConfigService configService, ConfigCryptoService crypto) {
        this.configService = configService;
        this.crypto = crypto;
    }

    /** SMTP 配置快照（每次发送按当前配置构建，不在启动期固化） */
    static final class SmtpSettings {
        String host;
        int port = 587;
        String security = "starttls";
        String username;
        String password;
        String from;
        String fromName;
    }

    SmtpSettings load() {
        SmtpSettings c = new SmtpSettings();
        c.host = configService.get("notify.mail.host");
        c.port = configService.getInt("notify.mail.port", 587);
        c.security = configService.get("notify.mail.security");
        c.username = configService.get("notify.mail.username");
        c.from = configService.get("notify.mail.from");
        c.fromName = configService.get("notify.mail.fromName");
        c.password = decryptPassword();
        return c;
    }

    private String decryptPassword() {
        try {
            String stored = configService.get(PASSWORD_KEY);
            return stored == null || stored.isBlank() ? null : stored;
        } catch (Exception e) {
            log.warn("[MAIL] SMTP 口令读取失败: {}", e.toString());
            return null;
        }
    }

    void send(SmtpSettings cfg, String to, String subject, String html) throws Exception {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(cfg.host);
        sender.setPort(cfg.port <= 0 ? 587 : cfg.port);
        sender.setDefaultEncoding(StandardCharsets.UTF_8.name());
        boolean hasAuth = cfg.username != null && !cfg.username.isBlank();
        if (hasAuth) {
            sender.setUsername(cfg.username);
            sender.setPassword(cfg.password == null ? "" : cfg.password);
        }
        applyMailProperties(sender.getJavaMailProperties(), cfg, hasAuth);
        MimeMessageHelper msg = new MimeMessageHelper(sender.createMimeMessage(), false, StandardCharsets.UTF_8.name());
        String from = resolveFrom(cfg);
        String name = cfg.fromName == null || cfg.fromName.isBlank() ? "问渠" : cfg.fromName;
        msg.setFrom(from, name);
        msg.setTo(to);
        // MimeMessageHelper 已在构造时指定 UTF-8，主题走单参重载（双参重载在当前 Spring 版本不存在）
        msg.setSubject(subject);
        msg.setText(html, true);
        sender.send(msg.getMimeMessage());
    }

    private static void applyMailProperties(Properties p, SmtpSettings cfg, boolean hasAuth) {
        p.put("mail.smtp.auth", String.valueOf(hasAuth));
        p.put("mail.smtp.timeout", "10000");
        p.put("mail.smtp.connectiontimeout", "10000");
        p.put("mail.smtp.writetimeout", "15000");
        String sec = cfg.security == null ? "starttls" : cfg.security.trim().toLowerCase();
        if ("ssl".equals(sec)) {
            p.put("mail.smtp.ssl.enable", "true");
        } else if ("starttls".equals(sec)) {
            p.put("mail.smtp.starttls.enable", "true");
        }
    }

    private static String resolveFrom(SmtpSettings cfg) {
        String from = cfg.from == null || cfg.from.isBlank() ? cfg.username : cfg.from;
        if (from == null || from.isBlank()){ throw new IllegalStateException("发件人地址还没填"); }
        return from;
    }
}
