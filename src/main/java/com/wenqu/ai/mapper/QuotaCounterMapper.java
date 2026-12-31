package com.wenqu.ai.mapper;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 配额计数行（并发 / 挂起 / 子轮）：条件更新原子占位，释放幂等，对账按 c_ai_run 真实活跃数覆盖。 */
@Mapper
public interface QuotaCounterMapper {

    @Insert("INSERT IGNORE INTO c_ai_quota_counter (tenant_id, subject_type, subject_id, dimension, used, update_time) "
            + "VALUES (#{tenantId}, #{subjectType}, #{subjectId}, #{dimension}, 0, NOW())")
    int ensureRow(@Param("tenantId") String tenantId, @Param("subjectType") String subjectType,
                  @Param("subjectId") String subjectId, @Param("dimension") String dimension);

    /** 条件 +1：只在 used < limit 时成功（返回 1），否则 0。limit 必须 > 0。 */
    @Update("UPDATE c_ai_quota_counter SET used = used + 1, update_time = NOW() "
            + "WHERE tenant_id = #{tenantId} AND subject_type = #{subjectType} AND subject_id = #{subjectId} "
            + "AND dimension = #{dimension} AND used < #{limit}")
    int tryIncrement(@Param("tenantId") String tenantId, @Param("subjectType") String subjectType,
                     @Param("subjectId") String subjectId, @Param("dimension") String dimension,
                     @Param("limit") int limit);

    /** 无条件 +1（该层不限时仍记账，供视图/对账使用）。 */
    @Update("UPDATE c_ai_quota_counter SET used = used + 1, update_time = NOW() "
            + "WHERE tenant_id = #{tenantId} AND subject_type = #{subjectType} AND subject_id = #{subjectId} "
            + "AND dimension = #{dimension}")
    int increment(@Param("tenantId") String tenantId, @Param("subjectType") String subjectType,
                  @Param("subjectId") String subjectId, @Param("dimension") String dimension);

    /** 幂等释放：used 不低于 0。 */
    @Update("UPDATE c_ai_quota_counter SET used = GREATEST(used - 1, 0), update_time = NOW() "
            + "WHERE tenant_id = #{tenantId} AND subject_type = #{subjectType} AND subject_id = #{subjectId} "
            + "AND dimension = #{dimension}")
    int release(@Param("tenantId") String tenantId, @Param("subjectType") String subjectType,
                @Param("subjectId") String subjectId, @Param("dimension") String dimension);

    @Insert("INSERT INTO c_ai_quota_counter (tenant_id, subject_type, subject_id, dimension, used, update_time) "
            + "VALUES (#{tenantId}, #{subjectType}, #{subjectId}, #{dimension}, #{used}, NOW()) "
            + "ON DUPLICATE KEY UPDATE used = VALUES(used), update_time = NOW()")
    int upsertUsed(@Param("tenantId") String tenantId, @Param("subjectType") String subjectType,
                   @Param("subjectId") String subjectId, @Param("dimension") String dimension,
                   @Param("used") int used);

    @Select("SELECT used FROM c_ai_quota_counter WHERE tenant_id = #{tenantId} "
            + "AND subject_type = #{subjectType} AND subject_id = #{subjectId} AND dimension = #{dimension}")
    Integer findUsed(@Param("tenantId") String tenantId, @Param("subjectType") String subjectType,
                     @Param("subjectId") String subjectId, @Param("dimension") String dimension);

    /** 对账用：某维度全部计数行（键：t/st/si/used）。 */
    @Select("SELECT tenant_id AS t, subject_type AS st, subject_id AS si, used AS used "
            + "FROM c_ai_quota_counter WHERE dimension = #{dimension}")
    List<Map<String, Object>> listAllByDimension(@Param("dimension") String dimension);

    /** 对账用：活跃顶层 Run 按租户+主体分组（键：t/st/si/cnt）。 */
    @Select("SELECT tenant_id AS t, principal_type AS st, principal_id AS si, COUNT(*) AS cnt "
            + "FROM c_ai_run WHERE status IN ('QUEUED','RUNNING') AND parent_run_id IS NULL "
            + "GROUP BY tenant_id, principal_type, principal_id")
    List<Map<String, Object>> activeTopLevelGroups();

    /** 对账用：活跃子轮按父 Run 分组（键：t/si/cnt）。 */
    @Select("SELECT tenant_id AS t, parent_run_id AS si, COUNT(*) AS cnt "
            + "FROM c_ai_run WHERE status IN ('QUEUED','RUNNING') AND parent_run_id IS NOT NULL "
            + "GROUP BY tenant_id, parent_run_id")
    List<Map<String, Object>> activeChildGroups();

    /** 对账用：活跃工作流运行按租户+主体分组（键：t/st/si/cnt）。 */
    @Select("SELECT tenant_id AS t, "
            + "CASE WHEN api_key_id IS NOT NULL AND api_key_id <> '' THEN 'api_key' ELSE 'user' END AS st, "
            + "CASE WHEN api_key_id IS NOT NULL AND api_key_id <> '' THEN api_key_id "
            + "ELSE COALESCE(triggered_by, '') END AS si, "
            + "COUNT(*) AS cnt FROM c_ai_workflow_run "
            + "WHERE status IN ('running','waiting_approval') "
            + "GROUP BY t, st, si")
    List<Map<String, Object>> activeWorkflowGroups();

    /** 对账用：等待人工 Run 按租户+主体分组（键：t/st/si/cnt）。 */
    @Select("SELECT tenant_id AS t, principal_type AS st, principal_id AS si, COUNT(*) AS cnt "
            + "FROM c_ai_run WHERE status = 'WAITING_HUMAN' "
            + "GROUP BY tenant_id, principal_type, principal_id")
    List<Map<String, Object>> waitingGroups();
}
