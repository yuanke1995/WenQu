package com.wenqu.ai.util;

import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.springframework.data.redis.core.BoundSetOperations;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import lombok.RequiredArgsConstructor;

/**
 * Redis 工具类（移植自 RuoYi-Vue {@code RedisCache}，按问渠约定改为构造器注入 + 类型化模板）。
 *
 * <p>两类方法并存，调用前先分清键里存的是什么：
 * <ul>
 *   <li><b>对象缓存方法</b>（{@code setCacheObject} / {@code getCacheObject} 等）：走
 *       {@link com.wenqu.ai.config.RedisConfig} 注册的 {@code RedisTemplate<String, Object>}，
 *       key 为明文字符串、value 为 fastjson2 带类型 JSON；</li>
 *   <li><b>裸字符串方法</b>（{@code setString} / {@code increment} / 队列 / Hash / Set / ZSet /
 *       {@code publish} / {@code execute} 等）：内部委托 {@code StringRedisTemplate}，
 *       与既有数据、Lua 脚本和旧副本保持完全一致的字节格式。</li>
 * </ul>
 *
 * <p>不要用对象缓存方法去读写裸字符串键（反之亦然）；两类模板都不自动加 {@code wenqu:} 前缀，
 * 新增缓存键请沿用项目既有前缀规范。
 */
@Component
@RequiredArgsConstructor
@SuppressWarnings("unchecked")
public class RedisUtil {

    private final RedisTemplate<String, Object> redisTemplate;
    private final StringRedisTemplate stringRedisTemplate;

    // ==================== 对象缓存（fastjson2 typed template） ====================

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
        return Boolean.TRUE.equals(stringRedisTemplate.delete(key));
    }

    /**
     * 删除集合对象。
     *
     * @param keys 多个键
     * @return 是否至少删除一个
     */
    public boolean deleteObject(final Collection<String> keys) {
        Long deleted = stringRedisTemplate.delete(keys);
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

    // ==================== 通用键操作（与 value 编码无关） ====================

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
        return Boolean.TRUE.equals(stringRedisTemplate.expire(key, Duration.of(timeout, unit.toChronoUnit())));
    }

    /**
     * 设置有效时间。
     *
     * @param key     Redis 键
     * @param timeout 超时时间
     * @return true=设置成功；false=设置失败
     */
    public boolean expire(final String key, final Duration timeout) {
        return Boolean.TRUE.equals(stringRedisTemplate.expire(key, timeout));
    }

    /**
     * 获取有效时间（秒）。
     *
     * @param key Redis 键
     * @return 有效时间
     */
    public long getExpire(final String key) {
        Long expire = stringRedisTemplate.getExpire(key);
        return expire == null ? -1L : expire;
    }

    /**
     * 判断 key 是否存在。
     *
     * @param key 键
     * @return true 存在 false 不存在
     */
    public Boolean hasKey(final String key) {
        return stringRedisTemplate.hasKey(key);
    }

    /**
     * 按模式游标扫描键集合（SCAN，非阻塞，不用 KEYS）。
     *
     * @param pattern 匹配模式，如 {@code wenqu:turn:in-flight:*}
     * @return 命中的键集合
     */
    public Set<String> scan(final String pattern) {
        Set<String> keys = new HashSet<>();
        ScanOptions options = ScanOptions.scanOptions().match(pattern).count(200).build();
        try (Cursor<String> cursor = stringRedisTemplate.scan(options)) {
            cursor.forEachRemaining(keys::add);
        }
        return keys;
    }

    // ==================== 裸字符串方法（委托 StringRedisTemplate） ====================

    /**
     * 写入裸字符串。
     *
     * @param key   Redis 键
     * @param value 字符串值
     */
    public void setString(final String key, final String value) {
        stringRedisTemplate.opsForValue().set(key, value);
    }

    /**
     * 写入裸字符串并设置过期时间。
     *
     * @param key     Redis 键
     * @param value   字符串值
     * @param timeout 过期时间
     */
    public void setString(final String key, final String value, final Duration timeout) {
        stringRedisTemplate.opsForValue().set(key, value, timeout);
    }

    /**
     * 仅当键不存在时写入裸字符串并设置过期时间（SET NX + TTL）。
     *
     * @param key     Redis 键
     * @param value   字符串值
     * @param timeout 过期时间
     * @return true=写入成功；false=键已存在
     */
    public boolean setStringIfAbsent(final String key, final String value, final Duration timeout) {
        return Boolean.TRUE.equals(stringRedisTemplate.opsForValue().setIfAbsent(key, value, timeout));
    }

    /**
     * 读取裸字符串。
     *
     * @param key Redis 键
     * @return 字符串值；不存在返回 null
     */
    public String getString(final String key) {
        return stringRedisTemplate.opsForValue().get(key);
    }

    /**
     * 读取并删除裸字符串（GETDEL）。
     *
     * @param key Redis 键
     * @return 原字符串值；不存在返回 null
     */
    public String getAndDeleteString(final String key) {
        return stringRedisTemplate.opsForValue().getAndDelete(key);
    }

    /**
     * 原子自增 1。
     *
     * @param key Redis 键
     * @return 自增后的值
     */
    public Long increment(final String key) {
        return stringRedisTemplate.opsForValue().increment(key);
    }

    /**
     * 原子自增指定步长。
     *
     * @param key   Redis 键
     * @param delta 步长
     * @return 自增后的值
     */
    public Long increment(final String key, final long delta) {
        return stringRedisTemplate.opsForValue().increment(key, delta);
    }

    /**
     * 左侧入队一个裸字符串。
     *
     * @param key   Redis 键
     * @param value 字符串值
     * @return 入队后的列表长度
     */
    public Long listLeftPush(final String key, final String value) {
        return stringRedisTemplate.opsForList().leftPush(key, value);
    }

    /**
     * 右侧入队一个裸字符串。
     *
     * @param key   Redis 键
     * @param value 字符串值
     * @return 入队后的列表长度
     */
    public Long listRightPush(final String key, final String value) {
        return stringRedisTemplate.opsForList().rightPush(key, value);
    }

    /**
     * 左侧出队。
     *
     * @param key Redis 键
     * @return 队首字符串；空列表返回 null
     */
    public String listLeftPop(final String key) {
        return stringRedisTemplate.opsForList().leftPop(key);
    }

    /**
     * 右侧出队。
     *
     * @param key Redis 键
     * @return 队尾字符串；空列表返回 null
     */
    public String listRightPop(final String key) {
        return stringRedisTemplate.opsForList().rightPop(key);
    }

    /**
     * 阻塞式右侧出队（BRPOP，超时返回 null）：跨实例结果回投用，避免高频轮询。
     *
     * @param key     Redis 键
     * @param timeout 最长阻塞等待时间
     * @return 队尾元素；超时/无元素返回 null
     */
    public String listRightPopBlocking(final String key, final Duration timeout) {
        return stringRedisTemplate.opsForList().rightPop(key, timeout);
    }

    /**
     * 读取列表全部元素。
     *
     * @param key Redis 键
     * @return 列表元素；不存在返回空列表
     */
    public List<String> listRange(final String key) {
        return stringRedisTemplate.opsForList().range(key, 0, -1);
    }

    /**
     * 列表长度。
     *
     * @param key Redis 键
     * @return 列表长度
     */
    public Long listSize(final String key) {
        return stringRedisTemplate.opsForList().size(key);
    }

    /**
     * 裁剪列表到指定闭区间。
     *
     * @param key   Redis 键
     * @param start 起始下标
     * @param end   结束下标
     */
    public void listTrim(final String key, final long start, final long end) {
        stringRedisTemplate.opsForList().trim(key, start, end);
    }

    /**
     * 从列表中移除与给定值相等的元素（LREM count=0：移除全部匹配）。
     *
     * @param key   Redis 键
     * @param value 要移除的原始列表元素
     * @return 实际移除的数量
     */
    public Long listRemove(final String key, final String value) {
        return stringRedisTemplate.opsForList().remove(key, 0, value);
    }

    /**
     * 写入 Hash 字段（裸字符串）。
     *
     * @param key   Redis 键
     * @param hKey  Hash 字段
     * @param value 字符串值
     */
    public void hashPut(final String key, final String hKey, final String value) {
        stringRedisTemplate.opsForHash().put(key, hKey, value);
    }

    /**
     * 批量写入 Hash 字段（裸字符串）。
     *
     * @param key    Redis 键
     * @param values 字段与值
     */
    public void hashPutAll(final String key, final Map<String, String> values) {
        HashOperations<String, String, String> ops = stringRedisTemplate.opsForHash();
        ops.putAll(key, values);
    }

    /**
     * 读取 Hash 全部字段（裸字符串）。
     *
     * @param key Redis 键
     * @return 字段与值
     */
    public Map<String, String> hashEntries(final String key) {
        HashOperations<String, String, String> ops = stringRedisTemplate.opsForHash();
        return ops.entries(key);
    }

    /**
     * 删除 Hash 单个字段。
     *
     * @param key  Redis 键
     * @param hKey Hash 字段
     * @return 是否删除成功
     */
    public boolean hashDelete(final String key, final String hKey) {
        HashOperations<String, String, String> ops = stringRedisTemplate.opsForHash();
        Long deleted = ops.delete(key, hKey);
        return deleted != null && deleted > 0;
    }

    /**
     * Set 添加一个成员（裸字符串）。
     *
     * @param key   Redis 键
     * @param value 成员值
     * @return 实际新增数量
     */
    public Long setAdd(final String key, final String value) {
        SetOperations<String, String> ops = stringRedisTemplate.opsForSet();
        return ops.add(key, value);
    }

    /**
     * 判断 Set 是否包含成员。
     *
     * @param key   Redis 键
     * @param value 成员值
     * @return 是否存在
     */
    public Boolean setIsMember(final String key, final String value) {
        SetOperations<String, String> ops = stringRedisTemplate.opsForSet();
        return ops.isMember(key, value);
    }

    /**
     * 读取 Set 全部成员。
     *
     * @param key Redis 键
     * @return 成员集合；不存在返回空集合
     */
    public Set<String> setMembers(final String key) {
        SetOperations<String, String> ops = stringRedisTemplate.opsForSet();
        return ops.members(key);
    }

    /**
     * 移除 Set 成员。
     *
     * @param key   Redis 键
     * @param value 成员值
     * @return 实际移除数量
     */
    public Long setRemove(final String key, final String value) {
        SetOperations<String, String> ops = stringRedisTemplate.opsForSet();
        return ops.remove(key, value);
    }

    /**
     * ZSet 添加成员及分数（裸字符串）。
     *
     * @param key   Redis 键
     * @param value 成员值
     * @param score 分数
     * @return 是否新增成功
     */
    public Boolean zAdd(final String key, final String value, final double score) {
        return stringRedisTemplate.opsForZSet().add(key, value, score);
    }

    /**
     * ZSet 移除成员。
     *
     * @param key   Redis 键
     * @param value 成员值
     * @return 实际移除数量
     */
    public Long zRemove(final String key, final String value) {
        return stringRedisTemplate.opsForZSet().remove(key, value);
    }

    /**
     * ZSet 删除分数区间内的成员。
     *
     * @param key Redis 键
     * @param min 最小分数
     * @param max 最大分数
     * @return 实际删除数量
     */
    public Long zRemoveRangeByScore(final String key, final double min, final double max) {
        return stringRedisTemplate.opsForZSet().removeRangeByScore(key, min, max);
    }

    /**
     * ZSet 统计分数区间内的成员数。
     *
     * @param key Redis 键
     * @param min 最小分数
     * @param max 最大分数
     * @return 成员数
     */
    public Long zCount(final String key, final double min, final double max) {
        return stringRedisTemplate.opsForZSet().count(key, min, max);
    }

    /**
     * ZSet 读取成员分数。
     *
     * @param key   Redis 键
     * @param value 成员值
     * @return 分数；不存在返回 null
     */
    public Double zScore(final String key, final String value) {
        return stringRedisTemplate.opsForZSet().score(key, value);
    }

    /**
     * 发布频道消息。
     *
     * @param channel 频道
     * @param message 消息内容
     */
    public void publish(final String channel, final String message) {
        stringRedisTemplate.convertAndSend(channel, message);
    }

    /**
     * 执行 Lua 脚本（参数按裸字符串序列化）。
     *
     * @param script 脚本
     * @param keys   键列表
     * @param args   脚本参数
     * @param <T>    返回值类型
     * @return 脚本返回值
     */
    public <T> T execute(final RedisScript<T> script, final List<String> keys, final Object... args) {
        return stringRedisTemplate.execute(script, keys, args);
    }

    /**
     * 探活（PING）。
     *
     * @return PONG
     */
    public String ping() {
        return stringRedisTemplate.execute((RedisCallback<String>) c -> c.ping());
    }

    /**
     * 读取 Redis 服务信息（INFO）。
     *
     * @param section 信息分区，如 {@code memory}
     * @return 信息键值
     */
    public Properties info(final String section) {
        return stringRedisTemplate.execute((RedisCallback<Properties>) c -> c.info(section));
    }
}
