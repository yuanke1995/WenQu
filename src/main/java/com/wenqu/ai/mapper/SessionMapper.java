package com.wenqu.ai.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.Session;

/**
 * AI 会话 Mapper
 *
 * @author yuanke
 */
@Mapper
public interface SessionMapper extends BaseMapper<Session> {

    /** 行级锁读取会话（消息序号分配路径用：锁行串行化同会话并发写）。
     *  自定义 SQL 不过滤逻辑删除——软删行同样需要可锁，避免补建占位后仍串行失败。 */
    @Select("SELECT * FROM c_ai_session WHERE id = #{id} FOR UPDATE")
    Session selectForUpdate(@Param("id") String id);

    /** 物理删除逻辑删除标记且更新时间早于截止时间的会话（过期数据清理；撤销窗口由保留期界定，幂等） */
    @Delete("DELETE FROM c_ai_session WHERE deleted = 1 AND update_time < #{cutoff}")
    int purgeDeletedOlderThan(@Param("cutoff") LocalDateTime cutoff);

    /** 增量同步：已从主列表移出的会话 id（软删/归档/内部会话/空会话），含已逻辑删除行，故用原生 SQL */
    @Select("SELECT id FROM c_ai_session WHERE user_id = #{uid} AND update_time >= #{since} "
            + "AND update_time <= #{until} AND (deleted = 1 OR archived = 1 "
            + "OR kind IN ('temp','team') OR COALESCE(message_count, 0) <= 0) LIMIT #{limit}")
    List<String> selectDeltaRemoved(@Param("uid") String uid,
                                    @Param("since") LocalDateTime since,
                                    @Param("until") LocalDateTime until,
                                    @Param("limit") int limit);

    /** 增量同步：本人主列表活动会话按工作区分组计数（project_id 可为 NULL） */
    @Select("SELECT project_id AS pid, COUNT(*) AS cnt FROM c_ai_session "
            + "WHERE user_id = #{uid} AND deleted = 0 AND archived = 0 "
            + "AND kind NOT IN ('temp','team') AND message_count > 0 GROUP BY project_id")
    List<java.util.Map<String, Object>> selectActiveCountsByProject(@Param("uid") String uid);

    /** 物理删除指定 id 的会话行（归档管理「永久删除」；消息行由 SessionArchiveService 连带处理） */
    @Delete("<script>DELETE FROM c_ai_session WHERE id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach></script>")
    int purgeByIds(@Param("ids") List<String> ids);
}
