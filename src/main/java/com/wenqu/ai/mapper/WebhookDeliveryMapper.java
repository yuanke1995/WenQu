package com.wenqu.ai.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.WebhookDelivery;

/**
 * 外部回调投递记录 Mapper（含多副本抢占 SQL）。
 *
 * @author yuanke
 */
public interface WebhookDeliveryMapper extends BaseMapper<WebhookDelivery> {

    /** 抢占到期 pending 行：原子置 sending + 租约，返回影响行数 */
    @Update("UPDATE c_ai_webhook_delivery "
            + "SET status = 'sending', claimed_by = #{workerId}, lease_until = #{leaseUntil} "
            + "WHERE status = 'pending' AND (next_retry_at IS NULL OR next_retry_at <= #{now}) "
            + "ORDER BY next_retry_at LIMIT #{limit}")
    int claimDue(@Param("workerId") String workerId, @Param("leaseUntil") LocalDateTime leaseUntil,
                 @Param("now") LocalDateTime now, @Param("limit") int limit);

    /** 回收超期租约，重新可抢 */
    @Update("UPDATE c_ai_webhook_delivery SET status = 'pending', claimed_by = NULL, lease_until = NULL "
            + "WHERE status = 'sending' AND lease_until < #{now}")
    int reclaimExpired(@Param("now") LocalDateTime now);

    /** 取回本 worker 抢占的在途行 */
    @Select("SELECT * FROM c_ai_webhook_delivery WHERE claimed_by = #{workerId} AND status = 'sending'")
    List<WebhookDelivery> claimedBy(@Param("workerId") String workerId);

    /** 清理已终态且过保留期的旧行；按批次删，避免大事务 */
    @Update("DELETE FROM c_ai_webhook_delivery WHERE status IN ('success', 'failed', 'exhausted') "
            + "AND finish_time < #{before} LIMIT #{limit}")
    int deleteFinishedBefore(@Param("before") LocalDateTime before, @Param("limit") int limit);
}
