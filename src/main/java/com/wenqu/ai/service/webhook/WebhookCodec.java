package com.wenqu.ai.service.webhook;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.util.OutboundWebhook;

/** 订阅写请求校验与编解码（从订阅服务拆出，保持类外耦合在上限内）。 */
public final class WebhookCodec {

    static void validate(WebhookSubscriptionService.SaveCmd cmd) {
        if (cmd == null){ throw new BizException("请填写回调配置"); }
        if (cmd.url() == null || cmd.url().isBlank()){ throw new BizException("回调地址不能为空"); }
        OutboundWebhook.assertUrl(cmd.url());
        if (cmd.events() == null || cmd.events().isEmpty()){ throw new BizException("请至少选择一个订阅事件"); }
        for (String e : cmd.events()) {
            if (!WebhookEventPublisher.ALL_EVENTS.contains(e)){ throw new BizException("不支持的事件：" + e); }
        }
        if (cmd.name() != null && cmd.name().length() > 100){ throw new BizException("订阅名称不能超过 100 字"); }
    }

    public static List<String> readSources(String filters) {
        if (filters == null || filters.isBlank()){ return List.of(); }
        try {
            Map<?, ?> m = JSON.parseObject(filters, Map.class);
            Object src = m == null ? null : m.get("sources");
            return src instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
        } catch (Exception e) {
            return List.of();
        }
    }

    public static String writeFilters(List<String> sources) {
        Set<String> allowed = new LinkedHashSet<>();
        if (sources != null) {
            for (String s : sources) {
                if (WebhookEventPublisher.SOURCE_OPTIONS.contains(s)){ allowed.add(s); }
            }
        }
        return JSON.toJSONString(Map.of("sources", allowed));
    }

    public static String encryptHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()){ return null; }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() == null || !e.getKey().matches("[A-Za-z0-9-]+")
                    || e.getValue() == null || e.getValue().isBlank()){ continue; }
            out.put(e.getKey(), "jwe:" + WebhookEventPublisher.encrypt(e.getValue()));
        }
        return out.isEmpty() ? null : JSON.toJSONString(out);
    }
}
