package com.wenqu.ai.service.session;

/**
 * 会话 Redis 键的唯一拼装口径（{@link SessionService} 与其拆出的协作者共用）。
 *
 * <p>Redis 只承载可丢缓存：键前缀写错不会报错，只会让缓存静默失效、或让旧键永远清不掉。
 * 所以前缀只在这里写一次，任何「清理会话缓存」的地方都从这里取，不在各自类里再抄一份字符串。
 */
final class SessionCacheKeys {

    /** 会话运行态缓存键前缀（按 sessionId 追加）。 */
    static final String PREFIX = "wenqu:session:";

    private SessionCacheKeys() {}

    /** 某个会话的运行态缓存键。 */
    static String of(String sessionId) {
        return PREFIX + sessionId;
    }
}
