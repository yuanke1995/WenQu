package com.wenqu.ai.util;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.BoundSetOperations;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Redis 工具类（移植自 RuoYi-Vue {@code RedisCache}，按问渠约定改为构造器注入 + 类型化模板）。
 *
 * <p>底层使用 {@link com.wenqu.ai.config.RedisConfig} 注册的 {@code RedisTemplate<String, Object>}：
 * key 为明文字符串、value 为 fastjson2 带类型 JSON。注意它不会自动加 {@code wenqu:} 前缀，
 * 新增缓存键请沿用项目既有前缀规范，避免与 {@code StringRedisTemplate} 写入的键混在一起。
 */
@Component
@RequiredArgsConstructor
@SuppressWarnings("unchecked")
public class RedisUtil {

    private final RedisTemplate<String, Object> redisTemplate;

    /**
     * 缓存基本的对象，Integer、String、实体类等。
     *
     * @param key   缓存的键值
     * @param value 缓存的值
     */
    public <T> void setCacheObject(final String key, final T value) {
        redisTemplate.opsForValue().set(key, value);
    }

    /**
     * 缓存基本的对象，并设置过期时间。
     *
     * @param key      缓存的键值
     * @param value    缓存的值
     * @param timeout  时间
     * @param timeUnit 时间颗粒度
     */
    public <T> void setCacheObject(final String key, final T value, final Integer timeout, final TimeUnit timeUnit) {
        redisTemplate.opsForValue().set(key, value, Duration.of(timeout, timeUnit.toChronoUnit()));
    }

    /**
     * 仅当键不存在时缓存对象并设置过期时间（SET NX + TTL）。
     *
     * @param key     缓存的键值
     * @param value   缓存的值
     * @param timeout 过期时间
     * @return true=写入成功；false=键已存在
     */
    public <T> boolean setCacheObjectIfAbsent(final String key, final T value, final Duration timeout) {
        return Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(key, value, timeout));
    }

    /**
     * 设置有效时间（秒）。
     *
     * @param key     Redis 键
     * @param timeout 超时时间
     * @return true=设置成功；false=设置失败
     */
    public boolean expire(final String key, final long timeout) {
        return expire(key, timeout, TimeUnit.SECONDS);
    }

    /**
     * 设置有效时间。
     *
     * @param key     Redis 键
     * @param timeout 超时时间
     * @param unit    时间单位
     * @return true=设置成功；false=设置失败
     */
    public boolean expire(final String key, final long timeout, final TimeUnit unit) {
        return Boolean.TRUE.equals(redisTemplate.expire(key, Duration.of(timeout, unit.toChronoUnit())));
    }

    /**
     * 设置有效时间。
     *
     * @param key     Redis 键
     * @param timeout 超时时间
     * @return true=设置成功；false=设置失败
     */
    public boolean expire(final String key, final Duration timeout) {
        return Boolean.TRUE.equals(redisTemplate.expire(key, timeout));
    }

    /**
     * 获取有效时间（秒）。
     *
     * @param key Redis 键
     * @return 有效时间
     */
    public long getExpire(final String key) {
        Long expire = redisTemplate.getExpire(key);
        return expire == null ? -1L : expire;
    }

    /**
     * 判断 key 是否存在。
     *
     * @param key 键
     * @return true 存在 false 不存在
     */
    public Boolean hasKey(final String key) {
        return redisTemplate.hasKey(key);
    }

    /**
     * 获得缓存的基本对象。
     *
     * @param key 缓存键值
     * @return 缓存键值对应的数据
     */
    public <T> T getCacheObject(final String key) {
        ValueOperations<String, Object> operation = redisTemplate.opsForValue();
        return (T) operation.get(key);
    }

    /**
     * 删除单个对象。
     *
     * @param key 缓存键值
     * @return 是否删除成功
     */
    public boolean deleteObject(final String key) {
        return Boolean.TRUE.equals(redisTemplate.delete(key));
    }

    /**
     * 删除集合对象。
     *
     * @param keys 多个键
     * @return 是否至少删除一个
     */
    public boolean deleteObject(final Collection<String> keys) {
        Long deleted = redisTemplate.delete(keys);
        return deleted != null && deleted > 0;
    }

    /**
     * 缓存 List 数据。
     *
     * @param key      缓存的键值
     * @param dataList 待缓存的 List 数据
     * @return 缓存的对象数量
     */
    public <T> long setCacheList(final String key, final List<T> dataList) {
        Long count = redisTemplate.opsForList().rightPushAll(key, dataList.toArray());
        return count == null ? 0 : count;
    }

    /**
     * 获得缓存的 list 对象。
     *
     * @param key 缓存的键值
     * @return 缓存键值对应的数据
     */
    public <T> List<T> getCacheList(final String key) {
        return (List<T>) redisTemplate.opsForList().range(key, 0, -1);
    }

    /**
     * 缓存 Set。
     *
     * @param key     缓存的键值
     * @param dataSet 缓存的数据
     * @return 缓存数据的对象
     */
    public <T> BoundSetOperations<String, T> setCacheSet(final String key, final Set<T> dataSet) {
        BoundSetOperations<String, T> setOperation = (BoundSetOperations<String, T>) redisTemplate.boundSetOps(key);
        Iterator<T> it = dataSet.iterator();
        while (it.hasNext()) {
            setOperation.add(it.next());
        }
        return setOperation;
    }

    /**
     * 获得缓存的 set。
     *
     * @param key 缓存的键值
     * @return 缓存的数据集合
     */
    public <T> Set<T> getCacheSet(final String key) {
        return (Set<T>) redisTemplate.opsForSet().members(key);
    }

    /**
     * 缓存 Map。
     *
     * @param key     缓存的键值
     * @param dataMap 缓存的数据
     */
    public <T> void setCacheMap(final String key, final Map<String, T> dataMap) {
        if (dataMap != null) {
            redisTemplate.opsForHash().putAll(key, dataMap);
        }
    }

    /**
     * 获得缓存的 Map。
     *
     * @param key 缓存的键值
     * @return 缓存的数据
     */
    public <T> Map<String, T> getCacheMap(final String key) {
        return (Map<String, T>) (Map<?, ?>) redisTemplate.opsForHash().entries(key);
    }

    /**
     * 往 Hash 中存入数据。
     *
     * @param key   Redis 键
     * @param hKey  Hash 键
     * @param value 值
     */
    public <T> void setCacheMapValue(final String key, final String hKey, final T value) {
        redisTemplate.opsForHash().put(key, hKey, value);
    }

    /**
     * 获取 Hash 中的数据。
     *
     * @param key  Redis 键
     * @param hKey Hash 键
     * @return Hash 中的对象
     */
    public <T> T getCacheMapValue(final String key, final String hKey) {
        HashOperations<String, Object, Object> opsForHash = redisTemplate.opsForHash();
        return (T) opsForHash.get(key, hKey);
    }

    /**
     * 获取多个 Hash 中的数据。
     *
     * @param key   Redis 键
     * @param hKeys Hash 键集合
     * @return Hash 对象集合
     */
    public <T> List<T> getMultiCacheMapValue(final String key, final Collection<Object> hKeys) {
        return (List<T>) redisTemplate.opsForHash().multiGet(key, hKeys);
    }

    /**
     * 删除 Hash 中的某条数据。
     *
     * @param key  Redis 键
     * @param hKey Hash 键
     * @return 是否成功
     */
    public boolean deleteCacheMapValue(final String key, final String hKey) {
        Long deleted = redisTemplate.opsForHash().delete(key, hKey);
        return deleted != null && deleted > 0;
    }

    /**
     * 按模式匹配获取键集合。
     *
     * @param pattern 字符串前缀
     * @return 键集合
     */
    public Collection<String> keys(final String pattern) {
        return redisTemplate.keys(pattern);
    }
}
