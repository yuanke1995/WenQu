package com.wenqu.ai.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.TeamInboxItem;

/**
 * 团队消息收件箱账本的数据访问。状态流转全部用 CAS（{@code WHERE status=…}），
 * 多副本并发 drain / 取消时只有一方能改成功。
 */
public interface TeamInboxItemMapper extends BaseMapper<TeamInboxItem> {

    @Select("SELECT * FROM c_ai_team_inbox_item WHERE dedup_key = #{dedupKey} LIMIT 1")
    TeamInboxItem byDedupKey(@Param("dedupKey") String dedupKey);

    @Select("SELECT * FROM c_ai_team_inbox_item WHERE id = #{id} LIMIT 1")
    TeamInboxItem byId(@Param("id") String id);

    @Select("<script>SELECT * FROM c_ai_team_inbox_item WHERE id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    List<TeamInboxItem> byIds(@Param("ids") List<String> ids);

    @Select("SELECT * FROM c_ai_team_inbox_item WHERE root_session_id = #{rootSessionId} "
            + "AND status = 'QUEUED' ORDER BY created_at DESC, id DESC LIMIT 200")
    List<TeamInboxItem> listQueuedByRoot(@Param("rootSessionId") String rootSessionId);

    @Select("SELECT * FROM c_ai_team_inbox_item WHERE root_session_id = #{rootSessionId} "
            + "AND target_session_id = #{targetSessionId} AND status = 'QUEUED' "
            + "ORDER BY created_at DESC, id DESC LIMIT 200")
    List<TeamInboxItem> listQueuedByTarget(@Param("rootSessionId") String rootSessionId,
                                           @Param("targetSessionId") String targetSessionId);

    @Select("SELECT * FROM c_ai_team_inbox_item WHERE root_session_id = #{rootSessionId} "
            + "AND status = 'APPLIED' ORDER BY applied_at DESC, id DESC LIMIT #{limit}")
    List<TeamInboxItem> listAppliedByRoot(@Param("rootSessionId") String rootSessionId,
                                          @Param("limit") int limit);

    @Select("SELECT * FROM c_ai_team_inbox_item WHERE root_session_id = #{rootSessionId} "
            + "AND target_session_id = #{targetSessionId} AND status = 'APPLIED' "
            + "ORDER BY applied_at DESC, id DESC LIMIT #{limit}")
    List<TeamInboxItem> listAppliedByTarget(@Param("rootSessionId") String rootSessionId,
                                            @Param("targetSessionId") String targetSessionId,
                                            @Param("limit") int limit);

    @Select("SELECT COUNT(*) FROM c_ai_team_inbox_item WHERE target_session_id = #{targetSessionId} "
            + "AND status = 'QUEUED'")
    int countQueued(@Param("targetSessionId") String targetSessionId);

    @Select("SELECT COUNT(*) FROM c_ai_team_inbox_item WHERE target_session_id = #{targetSessionId} "
            + "AND status = 'APPLIED'")
    int countApplied(@Param("targetSessionId") String targetSessionId);

    /** 待写入 Redis inbox 的 QUEUED 行（补偿/重试用）。 */
    @Select("SELECT * FROM c_ai_team_inbox_item WHERE target_session_id = #{targetSessionId} "
            + "AND status = 'QUEUED' AND inbox_pushed = 0 ORDER BY created_at ASC LIMIT 50")
    List<TeamInboxItem> unpushed(@Param("targetSessionId") String targetSessionId);

    /**
     * 已写 Redis 但停留超过 staleSeconds 的 QUEUED 行：用于对账（若 inbox 里已没有它，
     * 说明 Redis 弹出后进程崩溃、账本没来得及置 APPLIED）。
     */
    @Select("SELECT * FROM c_ai_team_inbox_item WHERE target_session_id = #{targetSessionId} "
            + "AND status = 'QUEUED' AND inbox_pushed = 1 "
            + "AND updated_at < NOW(3) - INTERVAL #{seconds} SECOND ORDER BY created_at ASC LIMIT 200")
    List<TeamInboxItem> pushedStale(@Param("targetSessionId") String targetSessionId,
                                    @Param("seconds") int seconds);

    /** 抢占入队写 Redis 的权利（0→1）。返回 0 表示已写过或被并发抢走。 */
    @Update("UPDATE c_ai_team_inbox_item SET inbox_pushed = 1, attempts = attempts + 1, last_error = NULL "
            + "WHERE id = #{id} AND status = 'QUEUED' AND inbox_pushed = 0")
    int claimPush(@Param("id") String id);

    /** 写 Redis 失败：退回待写入并记原因。 */
    @Update("UPDATE c_ai_team_inbox_item SET inbox_pushed = 0, last_error = #{error} "
            + "WHERE id = #{id} AND status = 'QUEUED'")
    int releasePush(@Param("id") String id, @Param("error") String error);

    /** 框架 InboxMiddleware 已消费（drain）：QUEUED → APPLIED，记录消费轮。 */
    @Update("<script>UPDATE c_ai_team_inbox_item SET status = 'APPLIED', applied_at = #{appliedAt}, "
            + "turn_id = COALESCE(#{turnId}, turn_id) WHERE status = 'QUEUED' AND id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int markApplied(@Param("ids") List<String> ids, @Param("turnId") String turnId,
                    @Param("appliedAt") LocalDateTime appliedAt);

    /** 用户取消：只允许取消仍排队的项（CAS）。 */
    @Update("UPDATE c_ai_team_inbox_item SET status = 'DROPPED', last_error = #{error} "
            + "WHERE id = #{id} AND root_session_id = #{rootSessionId} AND status = 'QUEUED'")
    int markDropped(@Param("id") String id, @Param("rootSessionId") String rootSessionId,
                    @Param("error") String error);

    /** 目标会话不存在等终态：记原因、不再自动唤醒。 */
    @Update("UPDATE c_ai_team_inbox_item SET status = 'FAILED', last_error = #{error} "
            + "WHERE id = #{id} AND status = 'QUEUED'")
    int markFailed(@Param("id") String id, @Param("error") String error);

    /** 唤醒/投递失败留痕（不改状态；界面可见最近原因）。 */
    @Update("UPDATE c_ai_team_inbox_item SET attempts = attempts + 1, last_error = #{error} "
            + "WHERE target_session_id = #{targetSessionId} AND status = 'QUEUED'")
    int noteQueuedError(@Param("targetSessionId") String targetSessionId,
                        @Param("error") String error);
}
