package com.wenqu.ai.service.openai;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Provider;
import com.wenqu.ai.service.model.ModelQuotaGuard;
import com.wenqu.ai.service.model.ModelQuotaService;
import com.wenqu.ai.service.model.ModelRegistryService;

/**
 * 聊天调用额度不足识别与文案收口（全平台聊天调用的唯一出口）。
 *
 * <p>做三件事：① 识别为额度不足时在供应商上登记并发通知；
 * ② 抛带可行动文案的 {@link BizException} 替代网关原文；
 * ③ <b>非额度问题一律原样抛出</b>——不在这里猜测任何其它失败的归因。
 */
public final class ChatQuotaEnforcer {

    private final ModelRegistryService registry;
    private final ModelQuotaService quotaService;

    ChatQuotaEnforcer(ModelRegistryService registry, ModelQuotaService quotaService) {
        this.registry = registry;
        this.quotaService = quotaService;
    }

    /**
     * @param err 原异常（Reactor 侧可能是任意 Throwable，故不收窄为 Exception）
     * @return 需要向上抛的异常（额度不足时是新造的 BizException，否则是原异常）
     */
    RuntimeException quotaAware(Throwable err, ModelRegistryService.ModelRoute route, String modelRef) {
        if (!ModelQuotaGuard.isQuotaExhausted(err)) {
            // 非额度问题原样上抛（Error 也照抛：吞掉它比原样冒泡危险得多）
            return err instanceof RuntimeException re
                    ? re : new IllegalStateException(String.valueOf(err.getMessage()), err);
        }
        // 登记（内部全捕获，失败只记 WARN：问答已经失败了，登记不能让它更糟）
        quotaService.markExhausted(route.providerId(), modelRef, rootMessage(err));
        Provider p = registry.providerById(route.providerId());
        return new BizException(ModelQuotaGuard.userMessage(p == null ? null : p.getName()));
    }

    /** 异常链根因文案（额度原因要展示给用户看，网关原文比"未知错误"有用） */
    private static String rootMessage(Throwable e) {
        Throwable cur = e;
        String last = null;
        int depth = 0;
        while (cur != null && depth++ < 12) {
            if (cur.getMessage() != null && !cur.getMessage().isBlank()){ last = cur.getMessage(); }
            cur = cur.getCause() == cur ? null : cur.getCause();
        }
        return last;
    }
}
