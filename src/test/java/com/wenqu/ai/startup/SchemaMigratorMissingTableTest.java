package com.wenqu.ai.startup;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SchemaMigrator 的建表边界回归：整表缺失时<b>不得</b>重放 V1 建表语句（建表归 Flyway 独管），
 * 只告警跳过。历史缺陷是「检测到新表先建表」分支对不存在的表永不触发（queryColumns 返回空列表
 * 而非 null），分支实际不可达；改成显式 tableExists 后，缺表走告警、不再尝试任何 DDL。
 */
class SchemaMigratorMissingTableTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SchemaMigrator migrator = new SchemaMigrator(jdbc);

    @Test
    void missingTableIsWarnedNotCreated() {
        // 所有表都不存在：tableExists 返回 0
        when(jdbc.queryForObject(contains("information_schema.TABLES"), eq(Integer.class), anyString()))
                .thenReturn(0);

        migrator.migrate();

        // 关键断言：不执行任何 CREATE TABLE / ALTER（表不存在时既不建表也不补列）
        verify(jdbc, never()).execute(contains("CREATE TABLE"));
        verify(jdbc, never()).execute(contains("ALTER TABLE"));
    }

    @Test
    void existingTableStillGetsColumnAndIndexPasses() {
        // 表存在，但列/索引查询返回空 → 会尝试补列/补索引（走 ALTER，不建表）
        when(jdbc.queryForObject(contains("information_schema.TABLES"), eq(Integer.class), anyString()))
                .thenReturn(1);
        when(jdbc.queryForList(contains("information_schema.COLUMNS"), eq(String.class), anyString()))
                .thenReturn(java.util.List.of());
        when(jdbc.queryForList(contains("information_schema.STATISTICS"), eq(String.class), anyString()))
                .thenReturn(java.util.List.of());

        migrator.migrate();

        // 表存在时允许 ALTER 补列/补索引，但绝不建表
        verify(jdbc, never()).execute(contains("CREATE TABLE"));
    }
}
