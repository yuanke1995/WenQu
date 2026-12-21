package com.wenqu.ai.service.config;

import com.wenqu.ai.config.ConfigSchemaService;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 配置表启动期存量迁移：同义键收敛、放宽默认值改写。
 *
 * <p>从 {@link ConfigService} 拆出；迁移只在 {@code ensureDefaults()} 之前执行一次。</p>
 */
@Slf4j
class ConfigMigrationSupport {

    private final ConfigStore store;
    private final ConfigSchemaService schema;
    private final ConfigDefaultsSeeder defaultsSeeder;

    ConfigMigrationSupport(ConfigStore store, ConfigSchemaService schema, ConfigDefaultsSeeder defaultsSeeder) {
        this.store = store;
        this.schema = schema;
        this.defaultsSeeder = defaultsSeeder;
    }

    /** 合并族折算结果。 */
    private record MergeAggregate(long merged, List<String> offSources, int counted) {
    }

    /**
     * 收敛族清单：旧键已从 defaults() 与 schema 移除，存量库旧行由 schema.sql 启动时幂等删除；
     * 本合并只服务升级后首轮折算存量行。
     */
    void migrateMergedRetentionAndCadence() {
        for (ConfigMigrationTables.MergeFamily fam : ConfigMigrationTables.MERGED_FAMILIES) {
            try {
                migrateOneFamily(fam);
            } catch (Exception e) {
                log.warn("[Config][收敛] {}（{}）迁移失败，仍按出厂默认运行: {}",
                        fam.newKey(), e.getClass().getSimpleName(), e.getMessage());
            }
        }
    }

    private void migrateOneFamily(ConfigMigrationTables.MergeFamily fam) {
        String newKey = fam.newKey();
        if (storedValue(newKey) != null) {
            log.info("[Config][收敛] {} 已有行（值 {}）⇒ 跳过合并，以库里的值为准（迁移只认第一次启动）",
                    newKey, storedValue(newKey));
            return;
        }
        Map<String, String> defs = defaults();
        MergeAggregate agg = collectMergeSources(fam, defs);
        if (agg.counted() == 0) {
            log.info("[Config][收敛] {} 没有可折算的存量值（旧键全部无行），交由默认值生效", newKey);
            return;
        }
        long merged = agg.offSources().isEmpty() ? agg.merged() : 0;
        store.insert(newKey, String.valueOf(merged), schema.helpOrDefault(newKey, "只读配置"));
        log.info("[Config][收敛] {}（{}）= {}{}，由 {} 个旧键折算；改前的各键值可在配置表旧行里核对",
                newKey, fam.humanName(), merged, fam.unit() == ConfigMigrationTables.MergeUnit.DAYS
                        ? " 天" : " ms", agg.counted());
        if (!agg.offSources().isEmpty()) {
            log.warn("[Config][收敛] 以下旧键原本被单独停用了（≤0）：{}。合并成单一键后无法逐任务停用，"
                            + "所以 {} 也写成 0 = 这一族整体停用。若只想让其中某件永久不清理，"
                            + "请改它的保留期键（≤0 = 不清理）；要让清理跑起来，把 {} 改回正数即可。",
                    agg.offSources(), newKey, newKey);
        }
    }

    private MergeAggregate collectMergeSources(ConfigMigrationTables.MergeFamily fam, Map<String, String> defs) {
        long merged = fam.intervalFamily() ? Long.MAX_VALUE : Long.MIN_VALUE;
        List<String> offSources = new ArrayList<>();
        int counted = 0;
        for (ConfigMigrationTables.MergeSource src : fam.sources()) {
            String raw = storedValue(src.key());
            String v = raw != null ? raw : defs.get(src.key());
            if (v == null || v.isBlank()){ continue; }
            long n;
            try {
                n = toUnit(Long.parseLong(v.trim()), src.unit(), fam.unit());
            } catch (NumberFormatException e) {
                log.warn("[Config][收敛] 源键 {} 的值「{}」不是数字，折算时忽略这一项", src.key(), v);
                continue;
            }
            counted++;
            if (n <= 0) {
                offSources.add(src.key() + "=" + v.trim());
            }
            merged = fam.intervalFamily() ? Math.min(merged, n) : Math.max(merged, n);
        }
        return new MergeAggregate(merged, offSources, counted);
    }

    /** 库里这一行的原值；<b>不走缓存</b>（本迁移跑在 reload() 之前，缓存还是空的）。无行回 null。 */
    private String storedValue(String key) {
        return store.get(key);
    }

    /**
     * 放宽默认值的存量迁移：只把<b>仍等于旧出厂默认</b>的行改写为新默认（{@link #ConfigMigrationTables.RELAXED_OLD_DEFAULTS}），
     * 管理员自定义过的值原样保留。二次启动行值已不再匹配旧默认 ⇒ 天然幂等，无需哨兵键。
     * <p>新装库没有行，直接由 {@code ensureDefaults()} 灌新默认，不受本方法影响。
     */
    void migrateRelaxedLimits() {
        Map<String, String> defs = defaults();
        List<String> migrated = new ArrayList<>();
        for (String[] pair : ConfigMigrationTables.RELAXED_OLD_DEFAULTS) {
            String key = pair[0];
            String newVal = defs.get(key);
            if (newVal == null || newVal.equals(pair[1])){ continue; }
            try {
                if (store.updateIfTrimEquals(key, pair[1], newVal)) {
                    migrated.add(key + ": " + pair[1] + "→" + newVal);
                }
            } catch (Exception e) {
                log.warn("[Config][放宽] {} 迁移失败（{}），仍按库里现值运行", key, e.getMessage());
            }
        }
        if (!migrated.isEmpty()) {
            log.info("[Config][放宽] 限制性参数默认放开：{} 个键仍是旧出厂值的行已改写为新默认（管理员自定义值不动）: {}",
                    migrated.size(), migrated);
        }
    }

    /** 放宽批次键的 schema def（×factor 折算存储口径）vs defaults() 字面量。 */
    List<String> relaxedDefMismatch(Map<String, String> seeds) {
        List<String> defDrift = new ArrayList<>();
        for (String[] pair : ConfigMigrationTables.RELAXED_OLD_DEFAULTS) {
            String key = pair[0];
            String defV = schema.defStoredValue(key);
            String seed = seeds.get(key);
            if (defV == null || seed == null){ continue; }
            boolean same;
            try {
                same = Double.parseDouble(defV) == Double.parseDouble(seed);
            } catch (NumberFormatException e) {
                same = defV.equals(seed);
            }
            if (!same){ defDrift.add(key + "(schema=" + defV + ", defaults=" + seed + ")"); }
        }
        return defDrift;
    }

    /** 单位归一：毫秒↔小时↔天。换算到「更大单位」时向上取整——保留期宁可多留一天，不可少留一天。 */
    private static long toUnit(long v, ConfigMigrationTables.MergeUnit from, ConfigMigrationTables.MergeUnit to) {
        if (from == to) {
            return v;
        }
        long ms = switch (from) {
            case MS -> v;
            case HOURS -> v * 3_600_000L;
            case DAYS -> v * 86_400_000L;
        };
        return switch (to) {
            case MS -> ms;
            case HOURS -> (ms + 3_600_000L - 1) / 3_600_000L;
            case DAYS -> (ms + 86_400_000L - 1) / 86_400_000L;
        };
    }

    /** 从 yml/env 读取默认值 */
    private Map<String, String> defaults() {
        return defaultsSeeder.seed();
    }
}
