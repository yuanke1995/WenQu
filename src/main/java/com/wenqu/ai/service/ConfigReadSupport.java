package com.wenqu.ai.service;

import com.wenqu.ai.config.ConfigSchemaService;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 配置读取相关的线程局部覆盖与 typed getter 兜底链。
 *
 * <p>从 {@link ConfigService} 拆出；覆盖层只作用于当前线程，池化线程用完必须清理。</p>
 */
class ConfigReadSupport {

    /** 评估批量对比用的线程局部参数覆盖（仅当前线程生效，finally 必须 clear；不写 DB 不污染配置） */
    private static final ThreadLocal<Map<String, String>> OVERRIDE = new ThreadLocal<>();

    /**
     * 个人配置覆盖（schema personal 字段）的线程局部快照：由问答流水线在装载身份后一次性载入
     * （键仅限 schema 标记 personal 的字段），只作用于本线程——管理端读取（Tomcat 线程）与
     * 定时任务/评估等无用户上下文的线程读到的仍是全局值。
     * <p>
     * 优先级：显式覆盖（{@link #putOverrides}，评估用）&gt; 个人覆盖 &gt; 全局缓存/默认值。
     * 池化线程复用，finally 必须 clear（见 {@link #clearUserOverrides()}）。
     */
    private static final ThreadLocal<Map<String, String>> USER_OVERRIDE = new ThreadLocal<>();

    /** 设置线程局部参数覆盖（评估用），返回 this 便于 finally 中 clearOverride */
    void putOverrides(Map<String, String> overrides) {
        if (overrides == null || overrides.isEmpty()){ return; }
        Map<String, String> cur = OVERRIDE.get();
        if (cur == null) {
            OVERRIDE.set(new HashMap<>(overrides));
        } else {
            cur.putAll(overrides);
        }
    }

    /** 清除线程局部参数覆盖（评估结束后必须调用） */
    void clearOverride() {
        OVERRIDE.remove();
    }

    /**
     * 装载本轮用户的个人配置覆盖（键仅限 schema 标记 personal 的字段）。
     * 调用方（问答流水线线程）负责 finally 里 {@link #clearUserOverrides()}；空/null 视为清除。
     */
    void putUserOverrides(Map<String, String> overrides) {
        if (overrides == null || overrides.isEmpty()) {
            USER_OVERRIDE.remove();
        } else {
            USER_OVERRIDE.set(new HashMap<>(overrides));
        }
    }

    /** 清除个人配置覆盖（池化线程复用，本轮问答结束必须调用） */
    void clearUserOverrides() {
        USER_OVERRIDE.remove();
    }

    /** 取当前线程个人配置覆盖的快照（副本，可能为空；供并行子线程重放，见 SubAgentOrchestrator） */
    Map<String, String> currentUserOverrides() {
        Map<String, String> cur = USER_OVERRIDE.get();
        return cur == null || cur.isEmpty() ? Map.of() : new HashMap<>(cur);
    }

    /**
     * 取当前线程参数覆盖的快照（副本，可能为空）。
     * <p>用途：把本轮覆盖**显式**交给并行子线程——ThreadLocal 不随任务提交跨线程继承，
     * 池化线程里读到的永远是空覆盖（静默退化为全局配置）。调用方在子线程内 putOverrides(snapshot)
     * 并在 finally 里 clearOverride()（线程复用，必须清）。
     */
    Map<String, String> currentOverrides() {
        Map<String, String> cur = OVERRIDE.get();
        return cur == null || cur.isEmpty() ? Map.of() : new HashMap<>(cur);
    }

    Map<String, String> evalOverrides() {
        return OVERRIDE.get();
    }

    Map<String, String> userOverrides() {
        return USER_OVERRIDE.get();
    }

    /**
     * 无参 typed getter 的兜底链：缓存/DB 值缺失或解析失败 → 回退 {@code defaults()} 的权威默认值
     * → 仍失败返回中性值。统一跟随声明默认，而不是散落的魔法兜底（getInt 兜 0 会把
     * chunk.maxImages 的解析失败变成"不限制"）；仅 defaults() 也未注册该 key 时落到中性值。
     */
    static <T> T getOrDefaultParsed(String key, Function<String, T> parser, T neutral,
                                    Function<String, String> getter, ConfigSchemaService schema,
                                    Supplier<Map<String, String>> defaults) {
        String raw = null;
        try {
            raw = getter.apply(key);
        } catch (Exception ignored) {
            // 读取本身异常（解密/覆盖层出错）按缺失处理，照样走兜底链
        }
        // 空值必须在解析**之前**短路：Boolean.parseBoolean("") 返回 false 且不抛异常，兜底链永远走不到
        // 第二级——「默认开的开关」在键未入库时会静默变成关。
        // 数值解析抛异常才落到兜底，效果相同，故统一在此处理。
        if (raw != null && !raw.isBlank()) {
            try {
                return parser.apply(raw.trim());
            } catch (Exception ignored) {
                // 值非法 → 走权威默认
            }
        }
        // 个人专属键没有全局层（见 get() 的隔离闸）：空值即终态，不得再拿 defaults() 的种子顶上，
        // 否则"管理员的模型被全平台使用"会从这条兜底漏回来
        if (schema.isPersonalOnly(key)) {
            return neutral;
        }
        String seed = defaults.get().get(key);
        try {
            return seed == null || seed.isBlank() ? neutral : parser.apply(seed.trim());
        } catch (Exception e) {
            return neutral;
        }
    }
}
