package com.wenqu.ai.service.ops;

import com.wenqu.ai.common.BizException;
import org.springframework.scheduling.support.CronExpression;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * 定时任务 cron 校验与下次执行时刻计算。
 */
final class ScheduledJobCron {

    /** 缺省时区（cron 按它解释） */
    static final String DEFAULT_ZONE = "Asia/Shanghai";

    /**
     * Spring 的 {@link CronExpression} **只接受 6 段**（含秒），而用户与平台版口径都是标准 5 段
     * （分 时 日 月 周）⇒ 解析前补一个秒位。直接喂 5 段会抛
     * "Cron expression must consist of 6 fields"。
     */
    private static final String SPRING_SECONDS_PREFIX = "0 ";

    private ScheduledJobCron() {
    }

    /** 校验 cron 与 timezone：**必须 5 段**（分 时 日 月 周）——与平台版口径一致（不接受含秒写法） */
    static void validateCron(String cron, String timezone) {
        String c = normalizeCron(cron);
        if (c.isEmpty()) {
            throw new BizException("定时规则不能为空");
        }
        if (c.split(" ").length != 5) {
            throw new BizException("定时规则需为 5 段（分 时 日 月 周），如 0 9 * * 1-5 表示工作日 9 点");
        }
        try {
            CronExpression.parse(SPRING_SECONDS_PREFIX + c);
        } catch (IllegalArgumentException e) {
            // 不把 Spring 的内部报错（含补位后的 6 段写法）透给用户，避免"我写的是 5 段它却说 6 段"
            throw new BizException("定时规则不合法（写法：分 时 日 月 周），如 0 9 * * 1-5 表示工作日 9 点");
        }
        zoneOf(timezone);
    }

    /**
     * 下一次执行时刻：cron 按 timezone 解释，得到**绝对时刻**后转成系统默认时区表示
     * （库里的 DATETIME 与 {@code LocalDateTime.now()} 比较，必须同一时区口径）。
     */
    static LocalDateTime nextRunAt(String cron, String timezone, LocalDateTime after) {
        CronExpression expr = CronExpression.parse(SPRING_SECONDS_PREFIX + normalizeCron(cron));
        ZonedDateTime next = expr.next(after.atZone(zoneOf(timezone)));
        return next == null ? null : next.withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
    }

    static String normalizeCron(String cron) {
        return cron == null ? "" : cron.trim().replaceAll("\\s+", " ");
    }

    static ZoneId zoneOf(String timezone) {
        String tz = (timezone == null || timezone.isBlank()) ? DEFAULT_ZONE : timezone.trim();
        try {
            return ZoneId.of(tz);
        } catch (Exception e) {
            throw new BizException("时区不合法：" + tz + "（如 Asia/Shanghai）");
        }
    }
}
