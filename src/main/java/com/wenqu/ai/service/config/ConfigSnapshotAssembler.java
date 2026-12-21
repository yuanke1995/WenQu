package com.wenqu.ai.service.config;

import com.wenqu.ai.config.ConfigSchemaService;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 设置页快照的视图组装（从 {@link ConfigService#snapshot()} 抽出的纯函数）。
 *
 * <p>分组由 defaults() 的键前缀自动派生；每个键给出 value/editable/tier/source/invalid 五项，
 * 设置页据此标出「这项此刻由谁决定」。无状态：defaults、解析链、敏感判定都由调用方传入。
 */
final class ConfigSnapshotAssembler {

    private ConfigSnapshotAssembler() {}

    static Map<String, Object> assemble(Map<String, String> defs, ConfigSchemaService schema,
                                        Function<String, ConfigService.Resolution> resolve,
                                        Predicate<String> sensitive) {
        Map<String, Object> result = new LinkedHashMap<>();
        // 分组由 defaults() 的键前缀自动派生：不再手写组名数组——漏一个前缀该组就永远回显不出来
        Set<String> groups = new LinkedHashSet<>();
        for (String k : defs.keySet()) {
            // 个人专属键没有全局槽位：回显出来只会得到 editable=true 的空槽位，而保存必被 update() 拒绝
            if (schema.isPersonalOnly(k)){ continue; }
            int dot = k.indexOf('.');
            if (dot > 0){ groups.add(k.substring(0, dot)); }
        }
        for (String g : groups) {
            Map<String, Object> items = new LinkedHashMap<>();
            for (Map.Entry<String, String> d : defs.entrySet()) {
                if (!d.getKey().startsWith(g + ".") || schema.isPersonalOnly(d.getKey())){ continue; }
                String shortKey = d.getKey().substring(g.length() + 1);
                ConfigService.Resolution r = resolve.apply(d.getKey());
                String value = r.value();
                if (sensitive.test(d.getKey()) && value.length() > 4) {
                    value = "****" + value.substring(value.length() - 4);
                }
                // 用 LinkedHashMap 而不是 Map.of：invalid 正常时就是 null，Map.of 塞 null 值会当场 NPE
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("value", value);
                one.put("editable", schema.isEditable(d.getKey()));
                one.put("tier", schema.tier(d.getKey()));
                // 分层可追溯：设置页据此标出「这项此刻由谁决定」——库里没行的出厂默认，
                // 正是「schema 有、defaults 无」那类静默错位唯一的界面线索
                one.put("source", r.layer().name());
                one.put("invalid", r.invalid());
                items.put(shortKey, one);
            }
            result.put(g, items);
        }
        return result;
    }
}
