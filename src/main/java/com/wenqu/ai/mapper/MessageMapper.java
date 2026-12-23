package com.wenqu.ai.mapper;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.Message;

/**
 * AI 消息 Mapper
 *
 * @author yuanke
 */
@Mapper
public interface MessageMapper extends BaseMapper<Message> {

    /** 按 ID 查询（忽略逻辑删除标记，撤销删除时定位已软删消息用；自定义 SQL 不经 @TableLogic 改写） */
    @Select("SELECT * FROM c_ai_message WHERE id = #{id}")
    Message selectByIdIgnoreDeleted(@Param("id") String id);

    /** 按会话+序号+角色查询（忽略逻辑删除，撤销删除时配对同组用户问题用） */
    @Select("SELECT * FROM c_ai_message WHERE session_id = #{sessionId} AND sequence = #{seq} AND role = #{role} " +
            "ORDER BY create_time DESC LIMIT 1")
    Message selectBySeqIgnoreDeleted(@Param("sessionId") String sessionId,
                                       @Param("seq") int seq,
                                       @Param("role") String role);

    /** 该会话最后一问（叫停时用它定位「本轮」的那条用户消息） */
    @Select("SELECT * FROM c_ai_message WHERE session_id = #{sessionId} AND role = 'user' AND deleted = 0 " +
            "ORDER BY sequence DESC LIMIT 1")
    Message selectLastUserMessage(@Param("sessionId") String sessionId);

    /** 该问之后是否已有助手消息：有则本轮产出过内容（半程正文/工具卡），不需要在问上补终止说明 */
    @Select("SELECT COUNT(1) FROM c_ai_message WHERE session_id = #{sessionId} AND role = 'assistant' " +
            "AND deleted = 0 AND sequence > #{seq}")
    int countAssistantAfter(@Param("sessionId") String sessionId, @Param("seq") int seq);

    /** 本轮最后一行（一问一答共用同一个 turn_id，取序号最大的那条）：失败原因该挂的那一行 */
    @Select("SELECT * FROM c_ai_message WHERE session_id = #{sessionId} AND turn_id = #{turnId} AND deleted = 0 " +
            "ORDER BY sequence DESC LIMIT 1")
    Message selectLastOfTurn(@Param("sessionId") String sessionId, @Param("turnId") String turnId);

    /** 给某一问写终止原因（stopped=用户叫停且本轮无回答） */
    @Update("UPDATE c_ai_message SET end_reason = #{reason} WHERE id = #{id}")
    int updateEndReason(@Param("id") String id, @Param("reason") String reason);

    /** 写本轮失败原因（挂在回答上，零产出轮挂在那一问上） */
    @Update("UPDATE c_ai_message SET fail_msg = #{msg} WHERE id = #{id}")
    int updateFailMsg(@Param("id") String id, @Param("msg") String msg);

    /** 恢复单条软删除消息（撤销删除用） */
    @Update("UPDATE c_ai_message SET deleted = 0 WHERE id = #{id}")
    int restoreById(@Param("id") String id);

    /** 会话内最大序号（物理查询：含已软删行）。删除轮次后序号不复用，撤销按 seq-1 精确配对依赖序号单调唯一 */
    @Select("SELECT COALESCE(MAX(sequence), 0) FROM c_ai_message WHERE session_id = #{sessionId}")
    int maxSequencePhysical(@Param("sessionId") String sessionId);

    /** 批量查询已存在消息 ID（忽略逻辑删除：软删消息仍在撤销窗口内，降级补写不得用同 ID 重插撞主键） */
    @Select("<script>SELECT id FROM c_ai_message WHERE id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach></script>")
    java.util.List<String> selectExistingIdsIncludingDeleted(@Param("ids") java.util.Collection<String> ids);

    /** 物理删除逻辑删除标记且创建时间早于截止时间的消息（过期数据清理；物理清除即"撤销删除"窗口终点，幂等） */
    @Delete("DELETE FROM c_ai_message WHERE deleted = 1 AND create_time < #{cutoff}")
    int purgeDeletedOlderThan(@Param("cutoff") LocalDateTime cutoff);

    /** 物理删除指定会话的全部消息行（归档管理「永久删除」连带删除，先于会话行执行） */
    @Delete("<script>DELETE FROM c_ai_message WHERE session_id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach></script>")
    int purgeBySessionIds(@Param("ids") java.util.List<String> ids);

    /**
     * 会话内带版本组标记的全部消息（**含已软删**，自定义 SQL 不经 @TableLogic 改写）：
     * 分支切换/历史回填按组聚合版本序列用。只取轻量列，行数=编辑/重新生成过的代表数，量级很小。
     */
    @Select("SELECT id, sequence, role, variant_group, variant_tail, deleted FROM c_ai_message "
            + "WHERE session_id = #{sessionId} AND variant_group IS NOT NULL ORDER BY sequence ASC")
    java.util.List<Message> selectVariantMessages(@Param("sessionId") String sessionId);

    /** 写分支版本组键与尾部快照（**含软删行**：被替换的旧版本代表已软删或即将软删，须经此精确改行） */
    @Update("UPDATE c_ai_message SET variant_group = #{group}, variant_tail = #{tail} WHERE id = #{id}")
    int updateVariantById(@Param("id") String id, @Param("group") String group, @Param("tail") String tail);

    // ==================== 使用统计聚合（按用户，经会话表过滤归属） ====================
    // tokens 为 JSON 字符串，总额取 $.total（缺失/非法 JSON 行被 JSON_VALID 与 CAST NULL 自然剔除）。
    // 自定义 SQL 不经 @TableLogic 改写，逻辑删除必须显式过滤（会话与消息两侧都要）。

    /** 每日 token 总量与回答轮数（role=assistant 且带合法 tokens；since 为 null 则不限时间，全量日清单供峰值/热力图共用） */
    @Select("<script>SELECT DATE_FORMAT(m.create_time, '%Y-%m-%d') AS d, "
            + "SUM(CAST(JSON_UNQUOTE(JSON_EXTRACT(m.tokens, '$.total')) AS UNSIGNED)) AS t, "
            + "COUNT(*) AS c "
            + "FROM c_ai_message m JOIN c_ai_session s ON m.session_id = s.id "
            + "WHERE s.user_id = #{userId} AND s.deleted = 0 AND m.deleted = 0 "
            + "AND m.role = 'assistant' AND m.tokens IS NOT NULL AND JSON_VALID(m.tokens) "
            + "<if test='since != null'>AND m.create_time &gt;= #{since}</if> "
            + "GROUP BY d ORDER BY d</script>")
    java.util.List<java.util.Map<String, Object>> statDailyTokens(@Param("userId") String userId,
                                                                  @Param("since") LocalDateTime since);

    /** 每日×模型 token 总量（趋势图与模型用量占比共用；model 为 NULL 的存量行原样返回，展示层归入「未知」） */
    @Select("SELECT DATE_FORMAT(m.create_time, '%Y-%m-%d') AS d, m.model AS model, "
            + "SUM(CAST(JSON_UNQUOTE(JSON_EXTRACT(m.tokens, '$.total')) AS UNSIGNED)) AS t "
            + "FROM c_ai_message m JOIN c_ai_session s ON m.session_id = s.id "
            + "WHERE s.user_id = #{userId} AND s.deleted = 0 AND m.deleted = 0 "
            + "AND m.role = 'assistant' AND m.tokens IS NOT NULL AND JSON_VALID(m.tokens) "
            + "AND m.create_time >= #{since} "
            + "GROUP BY d, model ORDER BY d")
    java.util.List<java.util.Map<String, Object>> statModelDaily(@Param("userId") String userId,
                                                                 @Param("since") LocalDateTime since);

    /** 有回答消息的活跃日期清单（全量，行数≤活跃天数，连续天数计算的原始数据） */
    @Select("SELECT DISTINCT DATE_FORMAT(m.create_time, '%Y-%m-%d') AS d "
            + "FROM c_ai_message m JOIN c_ai_session s ON m.session_id = s.id "
            + "WHERE s.user_id = #{userId} AND s.deleted = 0 AND m.deleted = 0 "
            + "AND m.role = 'assistant' ORDER BY d")
    java.util.List<String> statActiveDates(@Param("userId") String userId);

    /** 最长单会话时长（秒）：会话内首末消息时间差的最大值（跨天挂着的会话按真实跨度计） */
    @Select("SELECT COALESCE(MAX(t.span), 0) FROM ("
            + "SELECT TIMESTAMPDIFF(SECOND, MIN(m.create_time), MAX(m.create_time)) AS span "
            + "FROM c_ai_message m JOIN c_ai_session s ON m.session_id = s.id "
            + "WHERE s.user_id = #{userId} AND s.deleted = 0 AND m.deleted = 0 "
            + "GROUP BY m.session_id) t")
    Long statLongestSessionSeconds(@Param("userId") String userId);

    // ==================== 历史对话检索（平台内「问渠」问答记录，与框架 session_search 不同源） ====================

    /**
     * 在用户自己的问答记录里按关键词检索消息（命中 content），返回轻量行。
     * <p>只查 {@code kind != 'temp'} 的真实用户会话、两侧都过滤逻辑删除；按时间倒序限量。
     */
    @Select("<script>SELECT m.session_id AS sessionId, m.role AS role, m.content AS content, "
            + "m.create_time AS createTime, s.title AS title, s.agent_name AS agentName "
            + "FROM c_ai_message m JOIN c_ai_session s ON s.id = m.session_id "
            + "WHERE s.user_id = #{userId} AND s.deleted = 0 AND m.deleted = 0 "
            + "AND (s.kind IS NULL OR (s.kind != 'temp' AND s.kind != 'team')) "
            + "AND m.content LIKE CONCAT('%', #{keyword}, '%') "
            + "<if test='since != null'>AND m.create_time &gt;= #{since} </if>"
            + "ORDER BY m.create_time DESC LIMIT #{limit}</script>")
    java.util.List<java.util.Map<String, Object>> searchMessagesByKeyword(
            @Param("userId") String userId, @Param("keyword") String keyword,
            @Param("since") LocalDateTime since, @Param("limit") int limit);

    /** 读取一次会话的往来（按序号升序，限量；只返回角色/正文/时间等轻量列）。 */
    @Select("SELECT m.id AS id, m.session_id AS sessionId, m.role AS role, m.content AS content, "
            + "m.sequence AS sequence, m.create_time AS createTime "
            + "FROM c_ai_message m WHERE m.session_id = #{sessionId} AND m.deleted = 0 "
            + "ORDER BY m.sequence ASC, m.create_time ASC LIMIT #{limit}")
    java.util.List<java.util.Map<String, Object>> readConversationMessages(
            @Param("sessionId") String sessionId, @Param("limit") int limit);
}
