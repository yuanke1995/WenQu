package com.wenqu.ai.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.QuotaPolicy;

/** 配额覆盖策略表：按租户读取（解析器缓存）与唯一键查询。 */
@Mapper
public interface QuotaPolicyMapper extends BaseMapper<QuotaPolicy> {

    @Select("SELECT * FROM c_ai_quota_policy WHERE tenant_id = #{tenantId} AND subject_type = #{subjectType} "
            + "AND subject_id = #{subjectId} AND dimension = #{dimension} LIMIT 1")
    QuotaPolicy findOne(@Param("tenantId") String tenantId, @Param("subjectType") String subjectType,
                        @Param("subjectId") String subjectId, @Param("dimension") String dimension);

    @Select("SELECT * FROM c_ai_quota_policy WHERE tenant_id = #{tenantId} "
            + "ORDER BY subject_type, subject_id, dimension")
    List<QuotaPolicy> listByTenant(@Param("tenantId") String tenantId);
}
