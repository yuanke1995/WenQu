package com.wenqu.ai.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 平台级跨租户统计 Mapper（无实体，注解 SQL）。
 * <p>租户管理页的「租户总量 / 成员数 / 本月用量 / 单租户详情」都是跨租户经营数据，
 * 必须绕过行级租户谓词——调用方一律在 {@code TenantContext.asPlatform} 里调用，
 * 且 SQL 显式带目标租户 id（单租户统计）或用 group by 全量（清单统计）。
 * 与 {@link TenantMapper} 的分工：那是租户注册表 CRUD，这是只读统计，避免把聚合塞进实体 Mapper。
 *
 * @author yuanke
 */
@Mapper
public interface TenantStatsMapper {

    /** 本月各租户用量（平台清单）；列：tenantId / tokens */
    @Select("select tenant_id as tenantId, coalesce(sum(total_tokens), 0) as tokens from c_ai_usage_log "
            + "where create_time >= DATE_FORMAT(CURDATE(), '%Y-%m-01') group by tenant_id")
    List<Map<String, Object>> tokensByTenantThisMonth();

    @Select("select count(*) from c_ai_tenant")
    long countAllTenants();

    @Select("select count(*) from c_ai_tenant where status = 1")
    long countActiveTenants();

    @Select("select count(*) from c_ai_tenant where status = 0")
    long countSuspendedTenants();

    @Select("select count(*) from c_ai_tenant where status = 2")
    long countArchivedTenants();

    @Select("select count(*) from c_ai_tenant_request where status = 'pending'")
    long countPendingRequests();

    @Select("select count(*) from c_ai_tenant where create_time >= DATE_FORMAT(CURDATE(), '%Y-%m-01')")
    long countNewTenantsThisMonth();

    @Select("select coalesce(timestampdiff(hour, min(create_time), now()), 0) from"
            + " c_ai_tenant_request where status = 'pending'")
    long oldestPendingHours();

    /** 单租户下某张表的行数（表名由调用方传内部常量，不接用户输入） */
    @Select("select count(*) from ${table} where tenant_id = #{tenantId}")
    long countByTenant(@Param("table") String table, @Param("tenantId") String tenantId);

    /** 单租户本月用量 token 合计 */
    @Select("select coalesce(sum(total_tokens), 0) from c_ai_usage_log "
            + "where tenant_id = #{tenantId} and create_time >= DATE_FORMAT(CURDATE(), '%Y-%m-01')")
    long tokensThisMonth(@Param("tenantId") String tenantId);

    /** 单租户最近一次用量时间 */
    @Select("select max(create_time) from c_ai_usage_log where tenant_id = #{tenantId}")
    Object lastActiveAt(@Param("tenantId") String tenantId);
}
