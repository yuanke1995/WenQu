package com.wenqu.ai.service.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.ConfigMapper;
import com.wenqu.ai.model.Config;

/**
 * c_ai_config 表的行级读写封装。
 *
 * <p>从 {@link ConfigService} 拆出，把 MyBatis 实体与查询包装器收敛在一处，业务侧只面对键值。</p>
 */
@Component
class ConfigStore {

    private final ConfigMapper configMapper;

    ConfigStore(ConfigMapper configMapper) {
        this.configMapper = configMapper;
    }

    /** 全量读取键值（不经过缓存，顺序按库返回）。 */
    Map<String, String> loadAll() {
        List<Config> all = configMapper.selectList(new LambdaQueryWrapper<Config>());
        Map<String, String> map = new HashMap<>();
        for (Config c : all) {
            map.put(c.getConfigKey(), c.getConfigValue());
        }
        return map;
    }

    /** 库里这一行的原值；无行回 null。 */
    String get(String key) {
        Config c = configMapper.selectById(key);
        return c == null ? null : c.getConfigValue();
    }

    boolean exists(String key) {
        Long cnt = configMapper.selectCount(new LambdaQueryWrapper<Config>()
                .eq(Config::getConfigKey, key));
        return cnt != null && cnt != 0;
    }

    void insert(String key, String value, String remark) {
        Config c = new Config();
        c.setConfigKey(key);
        c.setConfigValue(value);
        c.setRemark(remark);
        configMapper.insert(c);
    }

    /** 有行改值、无行插入（插入时带 remark，已存在行不动 remark）。 */
    void save(String key, String value, String insertRemark) {
        Config c = configMapper.selectById(key);
        if (c == null) {
            insert(key, value, insertRemark);
        } else {
            c.setConfigValue(value);
            configMapper.updateById(c);
        }
    }

    /** 多键写库同一事务：中途失败整体回滚，不留下改了一半的配置。 */
    @Transactional(rollbackFor = Exception.class)
    public void saveAll(Map<String, String> updates, Function<String, String> remarkOf) {
        for (Map.Entry<String, String> kv : updates.entrySet()) {
            save(kv.getKey(), kv.getValue(), remarkOf.apply(kv.getKey()));
        }
    }

    /** 仅当行存在时改值。 */
    void updateExisting(String key, String value) {
        Config c = configMapper.selectById(key);
        if (c != null) {
            c.setConfigValue(value);
            configMapper.updateById(c);
        }
    }

    /** 删除一行（键改名迁移后清理旧键）。 */
    void delete(String key) {
        configMapper.deleteById(key);
    }

    /** 仅当行存在且去空白后的值等于 expected 时改写为 newVal。 */
    boolean updateIfTrimEquals(String key, String expected, String newVal) {
        Config c = configMapper.selectById(key);
        if (c == null || c.getConfigValue() == null) {
            return false;
        }
        if (!expected.equals(c.getConfigValue().trim())) {
            return false;
        }
        c.setConfigValue(newVal);
        configMapper.updateById(c);
        return true;
    }
}
