package com.wenqu.ai.config;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONReader;
import com.alibaba.fastjson2.JSONWriter;
import com.alibaba.fastjson2.filter.Filter;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;

import java.nio.charset.StandardCharsets;

/**
 * Redis 使用 fastjson2 序列化（移植自 RuoYi-Vue，反序列化白名单改为 {@code com.wenqu}）。
 *
 * <p>写入时带类型信息便于按原类型读回；读取时只允许白名单内的类，
 * 同时放行 JDK 基础类型/集合，避免反序列化任意类。
 */
public class FastJson2JsonRedisSerializer<T> implements RedisSerializer<T> {

    private static final Filter AUTO_TYPE_FILTER = JSONReader.autoTypeFilter(true, "com.wenqu");

    private final Class<T> clazz;

    public FastJson2JsonRedisSerializer(Class<T> clazz) {
        super();
        this.clazz = clazz;
    }

    @Override
    public byte[] serialize(T t) throws SerializationException {
        if (t == null) {
            return new byte[0];
        }
        return JSON.toJSONString(t, JSONWriter.Feature.WriteClassName).getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public T deserialize(byte[] bytes) throws SerializationException {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        String str = new String(bytes, StandardCharsets.UTF_8);
        return JSON.parseObject(str, clazz, AUTO_TYPE_FILTER);
    }
}
