package com.wenqu.ai.service.config;

import com.wenqu.ai.config.AppProperties;
import lombok.extern.slf4j.Slf4j;

import java.util.function.Function;

/**
 * 把配置缓存回写到 {@link AppProperties}，让直接读 bean 的消费方支持 DB/设置页热生效。
 *
 * <p>从 {@link ConfigService} 拆出，保持原有读值兜底与日志口径。</p>
 */
@Slf4j
class ConfigPropertiesSynchronizer {

    private final AppProperties properties;

    ConfigPropertiesSynchronizer(AppProperties properties) {
        this.properties = properties;
    }

    /**
     * 把「原由 ai-app.*（yml/env）在启动时绑定」的配置项，从缓存回写到 AppProperties。
     * <p>目的：这些项（chunk.maxSize、images.*、vision.*、session.*）的消费方直接调用
     * properties.getXxx()，若只加白名单不回写，设置页保存了也不会生效。
     * 在每次缓存（重）载入后调用一次，即可让消费方无需改动而支持 DB/设置页热生效。
     * <p>bean 是缓存派生视图（非第二份真源）：值非法/缺失时保留 bean 当前值（安全回退）。
     * 注：个别在构造期一次性读取的值（如 VisionService 的 RestClient 读超时）需重启才生效。
     */
    void sync(Function<String, String> getter) {
        try {
            // chunk.maxSize / chunk.headingDepth 不再回写 AppProperties：解析器已统一从 configService 读取，
            // 再回写一份进 bean 就形成双读取源——库级覆盖只写线程局部，读 bean 的旁路读不到（正是断链根因）
            AppProperties.Session session = properties.getSession();
            session.setMaxHistory(pInt(getter, "session.maxHistory", session.getMaxHistory()));
            session.setExpireMinutes(pInt(getter, "session.expireMinutes", session.getExpireMinutes()));
        } catch (Exception e) {
            log.warn("[Config] 回写 AppProperties 失败（沿用当前值）: {}", e.getMessage());
        }
    }

    private int pInt(Function<String, String> getter, String k, int def) {
        try { String v = getter.apply(k);
        return v == null || v.isBlank() ? def : Integer.parseInt(v.trim());
        }
        catch (Exception e) { return def; }
    }

    private long pLong(Function<String, String> getter, String k, long def) {
        try { String v = getter.apply(k);
        return v == null || v.isBlank() ? def : Long.parseLong(v.trim());
        }
        catch (Exception e) { return def; }
    }

    private double pDouble(Function<String, String> getter, String k, double def) {
        try { String v = getter.apply(k);
        return v == null || v.isBlank() ? def : Double.parseDouble(v.trim());
        }
        catch (Exception e) { return def; }
    }

    private boolean pBool(Function<String, String> getter, String k, boolean def) {
        try { String v = getter.apply(k);
        return v == null || v.isBlank() ? def : Boolean.parseBoolean(v.trim());
        }
        catch (Exception e) { return def; }
    }
}
