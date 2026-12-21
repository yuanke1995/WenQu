package com.wenqu.ai.agentx;

import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.function.Supplier;

/**
 * 在工具线程上复原「这一轮是谁、这一轮显式改过哪些检索参数」，用完复原回去。
 */
@Component
@RequiredArgsConstructor
class WenquAgentxCallerSupport {

    private final ConfigService configService;

    /**
     * 在工具线程上复原「这一轮是谁、这一轮显式改过哪些检索参数」，用完复原回去。
     * <p>不复原的后果：{@code AgentService#get} 内部带登录户可读校验，弹性线程上没身份
     * 就返回 null，于是咨询把「权限问题」报成了「查无这位助手（id 不在清单里）」——排查方向直接被带偏。
     * <p>{@code putOverrides} 是合并语义，所以必须先清再装，否则设置页那份覆盖对工具侧静默失效。
     */
    <T> T asCaller(WenquAgentxTools.TurnHooks hooks, Supplier<T> action) {
        AutoCloseable identity = RequestUser.restore(hooks.identity());
        try {
            Map<String, String> prev = configService.currentOverrides();
            Map<String, String> prevUser = configService.currentUserOverrides();
            configService.putOverrides(hooks.overrides());
            configService.putUserOverrides(hooks.userOverrides());
            try {
                return action.get();
            } finally {
                configService.clearOverride();
                configService.clearUserOverrides();
                if (!prev.isEmpty()) {
                    configService.putOverrides(prev);
                }
                if (!prevUser.isEmpty()) {
                    configService.putUserOverrides(prevUser);
                }
            }
        } finally {
            try {
                identity.close();
            } catch (Exception e) {
                RequestUser.clear();
            }
        }
    }
}
