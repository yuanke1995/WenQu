package com.wenqu.ai.service.session;

import java.util.List;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.User;
import com.wenqu.ai.service.org.OrgService;
import lombok.extern.slf4j.Slf4j;

/**
 * 会话自动归档的个人偏好口径（c_ai_user.auto_archive_enabled/days 两列的唯一解释处）。
 *
 * <p>独立成类而不是摊进 {@link OrgService}：归档偏好有三个消费方（偏好读 / 偏好写 / 归档调度），
 * 取值口径（开=1 视为关的天数白名单）必须只有一份——摊进大类会变成三处各自为政。
 * 读写仍走 OrgService/UserMapper 的既有通道，这里只收口径。
 */
@Slf4j
public final class SessionArchivePreference {

    /** 不活跃天数白名单（与「归档管理」页下拉一致） */
    public static final List<Integer> DAYS_CHOICES = List.of(3, 7, 15, 30);
    /** 天数缺省口径：未设置或越界按 7 */
    private static final int DEFAULT_DAYS = 7;

    private SessionArchivePreference() {
    }

    /** 自动归档是否开启（null=历史行缺省，视为关）。 */
    public static boolean enabledOf(User u) {
        return u != null && Integer.valueOf(1).equals(u.getAutoArchiveEnabled());
    }

    /** 自动归档天数（NULL 或不在白名单按 {@value #DEFAULT_DAYS}）。 */
    public static int daysOf(User u) {
        Integer v = u == null ? null : u.getAutoArchiveDays();
        return v != null && DAYS_CHOICES.contains(v) ? v : DEFAULT_DAYS;
    }

    /** 归档调度的天数：未开启返回 0（不归档），开启返回白名单内天数。 */
    public static int daysForSchedule(User u) {
        return enabledOf(u) ? daysOf(u) : 0;
    }

    /**
     * 偏好写入（在 OrgService.setPreference 的 updateById 之前调用）：
     * 开关 null=不修改；天数 null=不修改，非 null 必须在白名单内——
     * 越界值直接拒：静默归 7 会让「我明明选了 3 天怎么按 7 归档」无从排查。
     */
    public static void apply(User u, Boolean enabled, Integer days) {
        if (enabled != null) {
            u.setAutoArchiveEnabled(Boolean.TRUE.equals(enabled) ? 1 : 0);
        }
        if (days != null) {
            if (!DAYS_CHOICES.contains(days)) {
                throw new BizException("归档天数仅支持 3/7/15/30");
            }
            u.setAutoArchiveDays(days);
        }
    }
}
