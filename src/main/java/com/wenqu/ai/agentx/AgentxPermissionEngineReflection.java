package com.wenqu.ai.agentx;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionEngine;
import lombok.extern.slf4j.Slf4j;

/**
 * 临时的框架补丁：活轮内切换权限时，把 {@code ReActAgent.permissionEngineCache} 已经建好的
 * {@link PermissionEngine} 的上下文和规则一起换成新策略。
 *
 * <p><b>为什么必须要有它</b>：AgentScope 在一次 call 开始时把
 * {@code state.getPermissionContext()} 钉进一个 {@code PermissionEngine}，并存进
 * {@code CallExecution.permissionEngine} 与 {@code ReActAgent.permissionEngineCache}。之后在
 * {@code onActing} 里只改 {@code AgentState.permissionContext} 不会改变这个已经缓存、正在使用的
 * 引擎——实测表现为问渠工具闸已按新档位放行，框架仍按旧档位（如 research 的 EXPLORE）把调用判成
 * {@code DENIED}。而框架公开的 {@code replacePermissionContext(...)} 会写会话日志，活轮持有
 * 会话写租约时被 {@code Session already has an active writer} 拒绝，也走不通。
 *
 * <p><b>这是临时绕法，不是正确结构</b>：依赖 {@code ReActAgent} 的私有字段
 * {@code permissionEngineCache} / {@code slotKey} 和 {@link PermissionEngine} 的私有字段名。
 * 升级 AgentScope 后必须复查（上层看 {@code AgentxPermissionContextSync#syncLive} 的调用点）。
 * 官方如果提供活轮内刷新 PermissionEngine 的 API，或合入 {@code ON_CHECK_PERMISSION} 中间件
 * （agentscope-java#4957），应立即删掉本类。
 *
 * <p>只替换引擎对象里的字段、不替换对象本身：{@code CallExecution.permissionEngine} 持有的是
 * 同一个对象引用，替换集合里那个引用不能影响正在执行的那次 call。
 */
@Slf4j
final class AgentxPermissionEngineReflection {

    /** ReActAgent 的私有字段名（AgentScope 2.1.0-BETA1）。 */
    private static final String ENGINE_CACHE_FIELD = "permissionEngineCache";
    /** ReActAgent.slotKey(String userId, String sessionId)。 */
    private static final String SLOT_KEY_METHOD = "slotKey";
    /** PermissionEngine 的私有最终字段（构造时由 context 派生）。 */
    private static final String[] ENGINE_FIELDS = {"context", "allowRules", "denyRules", "askRules"};

    private AgentxPermissionEngineReflection() {
    }

    /**
     * 把当前 call 正在用的那个 PermissionEngine 原地切换到新上下文。
     *
     * @return true=已找到并替换；false=未找到缓存或反射失败（调用方应把 state 改回去并告警）
     */
    static boolean swap(Object delegate, String uid, String sessionId, PermissionContextState expected) {
        try {
            Object cache = field(delegate, ENGINE_CACHE_FIELD);
            Method slotKey = delegate.getClass().getDeclaredMethod(SLOT_KEY_METHOD, String.class, String.class);
            slotKey.setAccessible(true);
            String key = (String) slotKey.invoke(null, uid, sessionId);
            if (!(cache instanceof Map<?, ?> map)) {
                return false;
            }
            Object cached = map.get(key);
            if (!(cached instanceof PermissionEngine engine)) {
                log.warn("[PERM] 临时引擎补丁未找到 PermissionEngine（cache key={}），放弃反射刷新", key);
                return false;
            }
            // 新建一个按新上下文算好规则表的引擎，再把它的私有字段拷进 call 里持有的旧引擎对象。
            PermissionEngine fresh = new PermissionEngine(expected);
            for (String name : ENGINE_FIELDS) {
                setField(engine, name, field(fresh, name));
            }
            log.info("[PERM] 已通过临时反射刷新活轮 PermissionEngine context/rules session={} uid={}",
                    sessionId, uid);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.warn("[PERM] 临时引擎反射补丁失败（会回退本轮策略）session={}: {}", sessionId, e.toString());
            return false;
        }
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static void setField(Object target, String name, Object value) throws ReflectiveOperationException {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }
}
