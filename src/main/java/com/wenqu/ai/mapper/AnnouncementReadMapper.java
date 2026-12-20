package com.wenqu.ai.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 公告已读回执 Mapper（纯关系表，复合主键 ann_id+uid，无实体：直接注解 SQL）。
 * <p>与 {@link MenuApiMapper} 同一范式——MyBatis-Plus 不便处理复合主键。
 * 回执表按 tenant_id 行级隔离：写入显式带<b>公告归属租户</b>（superadmin 可跨租户发公告，
 * 回执归属跟公告走、不跟当前线程租户），由 {@code WenquTenantLineHandler.ignoreInsert}
 * 避免拦截器补第二份 tenant_id。
 *
 * @author yuanke
 */
@Mapper
public interface AnnouncementReadMapper {

    /** 物理删公告时级联清回执（与公告删除同一事务） */
    @Delete("DELETE FROM c_ai_announcement_read WHERE ann_id = #{annId}")
    int deleteByAnnId(@Param("annId") String annId);

    /** 记已读（幂等：同一公告同一人只留一行） */
    @Insert("INSERT IGNORE INTO c_ai_announcement_read (tenant_id, ann_id, uid, read_time) "
            + "VALUES (#{tenantId}, #{annId}, #{uid}, NOW())")
    int insertIgnore(@Param("tenantId") String tenantId, @Param("annId") String annId, @Param("uid") String uid);

    /** 已读计数（按公告聚合；Java 侧再按当前列表的 id 过滤） */
    @Select("SELECT ann_id, COUNT(*) AS cnt FROM c_ai_announcement_read GROUP BY ann_id")
    List<Map<String, Object>> countGroupByAnnId();

    /** 当前用户已读的公告 id */
    @Select("SELECT ann_id FROM c_ai_announcement_read WHERE uid = #{uid}")
    List<String> annIdsOfUid(@Param("uid") String uid);
}
