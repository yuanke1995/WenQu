package com.wenqu.ai.service.session;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.util.RequestUser;

/**
 * 会话归属的唯一判据（{@link SessionService} 与其拆出的协作者共用）。
 *
 * <p>「必须是真实登录用户」这条口径散成多份就会漂：一处漏判 SYSTEM，他人会话就会被当成自己的。
 * 所以只在这里判一次，需要它的类都调这里。
 */
final class SessionUsers {

    private SessionUsers() {}

    /**
     * 会话归属必须是真实登录用户；空值或 SYSTEM 一律按未登录拒绝（fail-loud）。
     *
     * @return 原样返回的 userId（便于链式使用）
     */
    static String require(String userId) {
        if (userId == null || userId.isBlank() || RequestUser.SYSTEM.equals(userId)) {
            throw new BizException(401, "请先登录");
        }
        return userId;
    }
}
