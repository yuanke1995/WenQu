package com.wenqu.ai.service.config;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.core.env.Environment;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.config.ConfigSchemaService;
import com.wenqu.ai.service.knowledge.KeywordIndexService;
import com.wenqu.ai.util.RedisUtil;

/**
 * 配额键改名迁移：旧键 quota.run.maxActive.apiKey 以 .apiKey 结尾被当成密钥加密入库，
 * 启动时应解密并迁到 perApiKey 新键、删旧行，避免设置页把它标成「值有问题」。
 */
class ConfigQuotaKeyMigrationTest {

    @Test
    @DisplayName("旧键的 JWE 密文解密后写入新键并删除旧行")
    void migratesEncryptedApiKeyQuotaRowToPlainPerApiKeyRow() {
        ConfigStore store = mock(ConfigStore.class);
        ConfigCryptoService crypto = mock(ConfigCryptoService.class);
        ConfigSchemaService schema = mock(ConfigSchemaService.class);
        when(store.get("quota.run.maxActive.apiKey")).thenReturn("JWE:old");
        when(crypto.decrypt("JWE:old")).thenReturn("99");
        when(store.exists("quota.run.maxActive.perApiKey")).thenReturn(false);
        when(schema.helpOrDefault(anyString(), anyString())).thenReturn("remark");
        ConfigService svc = new ConfigService(store, new AppProperties(), mock(Environment.class),
                mock(RedisUtil.class), new RedisProperties(), mock(KeywordIndexService.class), crypto, schema,
                mock(ConfigDefaultsSeeder.class));

        svc.migrateQuotaApiKeyKeys();

        verify(store).insert("quota.run.maxActive.perApiKey", "99", "remark");
        verify(store).delete("quota.run.maxActive.apiKey");
    }
}
