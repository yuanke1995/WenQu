package com.wenqu.ai.service.knowledge;

import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.stereotype.Component;
import lombok.RequiredArgsConstructor;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.JedisPooled;

/**
 * 全局共享的 Jedis 连接池（各 per-KB 索引共用一个池，连接配置与全局 Redis 一致）。
 */
@Component
@RequiredArgsConstructor
final class KbRedisPool {

    private final RedisProperties redisProperties;

    private volatile JedisPooled sharedJedis;

    /** 全局共享的 Jedis 连接池（各 per-KB 索引共用一个池，连接配置与全局 Redis 一致） */
    synchronized JedisPooled sharedJedis() {
        if (sharedJedis == null) {
            String host = redisProperties.getHost();
            int port = redisProperties.getPort();
            DefaultJedisClientConfig.Builder cfg = DefaultJedisClientConfig.builder()
                    .connectionTimeoutMillis(5000)
                    .socketTimeoutMillis(5000);
            if (redisProperties.getPassword() != null && !redisProperties.getPassword().isBlank()) {
                cfg.password(redisProperties.getPassword());
            }
            sharedJedis = new JedisPooled(new HostAndPort(host, port), cfg.build());
        }
        return sharedJedis;
    }
}
