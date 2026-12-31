package com.wenqu.ai.mapper;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.ToolApproval;

/** 工具执行审批记录 Mapper（含通用 Interaction 的 owner 维度 CAS）。 */
public interface ToolApprovalMapper extends BaseMapper<ToolApproval> {

    @Select("SELECT status FROM c_ai_tool_approval WHERE id = #{id}")
    String findStatusById(@Param("id") String id);

    @Select("SELECT * FROM c_ai_tool_approval WHERE owner_type = #{ownerType} AND owner_id = #{ownerId} "
            + "AND status = 'PENDING' ORDER BY created_at LIMIT 1")
    ToolApproval firstPendingByOwner(@Param("ownerType") String ownerType, @Param("ownerId") String ownerId);

    @Update("UPDATE c_ai_tool_approval SET status = #{rec.status}, answer = #{rec.answer}, "
            + "resolved_at = #{now} WHERE id = #{rec.id} AND owner_type = #{rec.ownerType} "
            + "AND owner_id = #{rec.ownerId} AND status = 'PENDING'")
    int answerPending(@Param("rec") ToolApproval rec, @Param("now") LocalDateTime now);

    @Update("UPDATE c_ai_tool_approval SET status = #{status}, resolved_at = #{now} "
            + "WHERE owner_type = #{ownerType} AND owner_id = #{ownerId} AND status = 'PENDING'")
    int markPendingByOwner(@Param("ownerType") String ownerType, @Param("ownerId") String ownerId,
                           @Param("status") String status, @Param("now") LocalDateTime now);
}
