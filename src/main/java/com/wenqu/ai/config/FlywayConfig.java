package com.wenqu.ai.config;

import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Flyway 启动策略：先 repair 再 migrate。
 * <p>
 * 本仓的 V1 基线允许随版本改写（2026-12-21 把 V1~V52 合并为单一基线时重写了整份文件），
 * 而存量库的 {@code flyway_schema_history} 里记录着旧 V1 的 checksum，直接 validate 会因
 * checksum mismatch 拒绝启动。{@link org.flywaydb.core.Flyway#repair()} 会把已应用迁移的
 * checksum 对齐到本地文件，再 {@code migrate()} 继续；已删除的历史迁移（V2~V52）由
 * {@code ignore-migration-patterns} 的 missing/future 规则容忍，不在此处理。
 * <p>
 * 注意：repair 会掩盖「已发布迁移被意外改写」的 checksum 告警——V2+ 迁移发布后不得再改，
 * 只有基线合并这类明确操作才允许改写已应用脚本。
 */
@Configuration
public class FlywayConfig {

    @Bean
    public FlywayMigrationStrategy repairThenMigrate() {
        return flyway -> {
            flyway.repair();
            flyway.migrate();
        };
    }
}
