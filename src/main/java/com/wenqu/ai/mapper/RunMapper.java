package com.wenqu.ai.mapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.Run;

/** 统一 Run 表：基础 CRUD + 状态机 CAS/lease SQL（所有并发写入都必须通过这里的条件更新）。 */
@Mapper
public interface RunMapper extends BaseMapper<Run> {

    @Select("SELECT * FROM c_ai_run WHERE run_id = #{runId}")
    Run findByRunId(@Param("runId") String runId);

    @Select("SELECT * FROM c_ai_run WHERE run_id = #{runId} FOR UPDATE")
    Run lockByRunId(@Param("runId") String runId);

    @Select("SELECT * FROM c_ai_run WHERE session_id = #{sessionId} ORDER BY create_time DESC LIMIT 1")
    Run findLatestBySession(@Param("sessionId") String sessionId);

    /** 当前挂起中的 Run（按等待起点升序，供管理端识别长期挂起） */
    @Select("SELECT run_id AS runId, principal_type AS principalType, principal_id AS principalId, "
            + "session_id AS sessionId, waiting_kind AS waitingKind, "
            + "COALESCE(update_time, create_time) AS waitingSince "
            + "FROM c_ai_run WHERE status = 'WAITING_HUMAN' "
            + "ORDER BY waitingSince ASC LIMIT 200")
    List<Map<String, Object>> listWaitingRuns();

    @Select("SELECT * FROM c_ai_run WHERE session_id = #{sessionId} "
            + "AND status IN ('QUEUED','RUNNING','WAITING_HUMAN') ORDER BY create_time DESC LIMIT 1")
    Run findActiveBySession(@Param("sessionId") String sessionId);

    @Select("SELECT * FROM c_ai_run WHERE tenant_id = #{tenantId} AND principal_type = #{principalType} "
            + "AND principal_id = #{principalId} AND idempotency_key = #{idempotencyKey} LIMIT 1")
    Run findByIdempotency(@Param("tenantId") String tenantId,
                          @Param("principalType") String principalType,
                          @Param("principalId") String principalId,
                          @Param("idempotencyKey") String idempotencyKey);

    @Select("SELECT r.run_id FROM c_ai_run r WHERE r.status = 'QUEUED' AND r.stop_requested_at IS NULL "
            + "AND EXISTS (SELECT 1 FROM c_ai_command c WHERE c.owner_type = 'run' AND c.owner_id = r.run_id "
            + "AND c.kind = 'answer' AND c.status = 'PENDING') ORDER BY r.create_time LIMIT #{limit}")
    List<String> findQueued(@Param("limit") int limit);

    @Select("SELECT run_id FROM c_ai_run WHERE status = 'RUNNING' AND lease_until IS NOT NULL "
            + "AND lease_until < #{now} ORDER BY lease_until LIMIT #{limit}")
    List<String> findExpiredRunning(@Param("now") LocalDateTime now, @Param("limit") int limit);

    @Update("UPDATE c_ai_run SET status = 'RUNNING', lease_owner = #{p.owner}, lease_until = #{p.until}, "
            + "heartbeat_at = #{p.now}, fencing_token = #{p.newToken}, update_time = #{p.now} "
            + "WHERE run_id = #{p.runId} AND status = 'QUEUED' AND fencing_token = #{p.oldToken} "
            + "AND stop_requested_at IS NULL")
    int claim(@Param("p") ClaimSpec p);

    /** 抢 lease 的参数包（超过 5 个字段用对象封装）。 */
    record ClaimSpec(String runId, String owner, LocalDateTime until, LocalDateTime now,
                     long oldToken, long newToken) {
    }

    @Update("UPDATE c_ai_run SET lease_until = #{until}, heartbeat_at = #{now}, update_time = #{now} "
            + "WHERE run_id = #{runId} AND status = 'RUNNING' AND fencing_token = #{token} "
            + "AND lease_owner = #{owner}")
    int renewLease(@Param("runId") String runId, @Param("owner") String owner,
                   @Param("token") long token, @Param("until") LocalDateTime until,
                   @Param("now") LocalDateTime now);

    @Update("UPDATE c_ai_run SET status = 'WAITING_HUMAN', waiting_kind = #{waitingKind}, "
            + "waiting_ref = #{waitingRef}, lease_owner = NULL, lease_until = NULL, heartbeat_at = NULL, "
            + "update_time = #{now} WHERE run_id = #{runId} AND status = 'RUNNING' "
            + "AND fencing_token = #{token} AND stop_requested_at IS NULL")
    int markWaitingHuman(@Param("runId") String runId, @Param("token") long token,
                         @Param("waitingKind") String waitingKind, @Param("waitingRef") String waitingRef,
                         @Param("now") LocalDateTime now);

    @Update("UPDATE c_ai_run SET status = 'QUEUED', waiting_kind = NULL, waiting_ref = NULL, "
            + "update_time = #{now} WHERE run_id = #{runId} AND status = 'WAITING_HUMAN'")
    int requeueWaitingHuman(@Param("runId") String runId, @Param("now") LocalDateTime now);

    @Update("UPDATE c_ai_run SET status = 'SUCCEEDED', lease_owner = NULL, lease_until = NULL, "
            + "heartbeat_at = NULL, waiting_kind = NULL, waiting_ref = NULL, finish_time = #{now}, "
            + "update_time = #{now} WHERE run_id = #{runId} AND status = 'RUNNING' "
            + "AND fencing_token = #{token}")
    int markSucceeded(@Param("runId") String runId, @Param("token") long token,
                      @Param("now") LocalDateTime now);

    @Update("UPDATE c_ai_run SET status = 'FAILED', error_code = #{errorCode}, "
            + "error_message = #{errorMessage}, lease_owner = NULL, lease_until = NULL, heartbeat_at = NULL, "
            + "waiting_kind = NULL, waiting_ref = NULL, finish_time = #{now}, update_time = #{now} "
            + "WHERE run_id = #{runId} AND status = 'RUNNING' AND fencing_token = #{token}")
    int markFailed(@Param("runId") String runId, @Param("token") long token,
                   @Param("errorCode") String errorCode, @Param("errorMessage") String errorMessage,
                   @Param("now") LocalDateTime now);

    @Update("UPDATE c_ai_run SET status = 'FAILED', error_code = #{errorCode}, error_message = #{errorMessage}, "
            + "finish_time = #{now}, update_time = #{now} WHERE run_id = #{runId} AND status = 'QUEUED'")
    int markQueuedFailed(@Param("runId") String runId, @Param("now") LocalDateTime now,
                         @Param("errorCode") String errorCode, @Param("errorMessage") String errorMessage);

    @Update("UPDATE c_ai_run SET status = 'STOPPED', waiting_kind = NULL, waiting_ref = NULL, "
            + "lease_owner = NULL, lease_until = NULL, heartbeat_at = NULL, finish_time = #{now}, "
            + "update_time = #{now} WHERE run_id = #{runId} AND status IN ('QUEUED','WAITING_HUMAN')")
    int markStoppedInactive(@Param("runId") String runId, @Param("now") LocalDateTime now);

    @Update("UPDATE c_ai_run SET status = 'STOPPED', waiting_kind = NULL, waiting_ref = NULL, "
            + "lease_owner = NULL, lease_until = NULL, heartbeat_at = NULL, finish_time = #{now}, "
            + "update_time = #{now} WHERE run_id = #{runId} AND status = 'RUNNING' "
            + "AND fencing_token = #{token}")
    int markStoppedRunning(@Param("runId") String runId, @Param("token") long token,
                           @Param("now") LocalDateTime now);

    @Update("UPDATE c_ai_run SET status = 'STOPPED', waiting_kind = NULL, waiting_ref = NULL, "
            + "lease_owner = NULL, lease_until = NULL, heartbeat_at = NULL, finish_time = #{now}, "
            + "update_time = #{now} WHERE run_id = #{runId} AND status = 'RUNNING' "
            + "AND stop_requested_at IS NOT NULL")
    int markStoppedRequested(@Param("runId") String runId, @Param("now") LocalDateTime now);

    @Update("UPDATE c_ai_run SET status = 'INTERRUPTED', error_code = #{errorCode}, "
            + "error_message = #{errorMessage}, lease_owner = NULL, lease_until = NULL, heartbeat_at = NULL, "
            + "waiting_kind = NULL, waiting_ref = NULL, finish_time = #{now}, update_time = #{now} "
            + "WHERE run_id = #{runId} AND status = 'RUNNING' AND lease_until IS NOT NULL "
            + "AND lease_until < #{now} AND stop_requested_at IS NULL")
    int markInterruptedExpired(@Param("runId") String runId, @Param("now") LocalDateTime now,
                               @Param("errorCode") String errorCode, @Param("errorMessage") String errorMessage);

    @Update("UPDATE c_ai_run SET stop_requested_at = #{now}, update_time = #{now} "
            + "WHERE run_id = #{runId} AND status IN ('QUEUED','RUNNING','WAITING_HUMAN') "
            + "AND stop_requested_at IS NULL")
    int requestStop(@Param("runId") String runId, @Param("now") LocalDateTime now);

    @Update("UPDATE c_ai_run SET next_seq = #{nextSeq}, update_time = #{now} WHERE run_id = #{runId}")
    int updateNextSeq(@Param("runId") String runId, @Param("nextSeq") long nextSeq,
                      @Param("now") LocalDateTime now);

    @Update("UPDATE c_ai_run SET next_seq = GREATEST(next_seq, #{seq}), update_time = #{now} "
            + "WHERE run_id = #{runId}")
    int advanceNextSeq(@Param("runId") String runId, @Param("seq") long seq,
                       @Param("now") LocalDateTime now);

    @Select("SELECT COUNT(*) FROM c_ai_run WHERE tenant_id = #{tenantId} "
            + "AND principal_type = #{principalType} AND principal_id = #{principalId} "
            + "AND status IN ('QUEUED','RUNNING','WAITING_HUMAN')")
    long countActiveByPrincipal(@Param("tenantId") String tenantId,
                                @Param("principalType") String principalType,
                                @Param("principalId") String principalId);

    @Select("SELECT run_id FROM c_ai_run WHERE parent_run_id = #{parentRunId} "
            + "AND status IN ('QUEUED','RUNNING','WAITING_HUMAN') ORDER BY create_time LIMIT 1")
    String findActiveChildRunId(@Param("parentRunId") String parentRunId);

    @Select("SELECT COUNT(*) FROM c_ai_run WHERE parent_run_id = #{parentRunId}")
    long countChildren(@Param("parentRunId") String parentRunId);

    @Select("SELECT * FROM c_ai_run WHERE status = 'WAITING_HUMAN' AND waiting_kind = 'child' "
            + "ORDER BY create_time LIMIT #{limit}")
    List<Run> findWaitingChildParents(@Param("limit") int limit);

    @Select("SELECT COUNT(*) FROM c_ai_run WHERE tenant_id = #{tenantId} "
            + "AND status IN ('QUEUED','RUNNING','WAITING_HUMAN')")
    long countActiveByTenant(@Param("tenantId") String tenantId);
}
