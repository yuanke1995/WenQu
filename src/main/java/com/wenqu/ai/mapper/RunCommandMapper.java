package com.wenqu.ai.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.RunCommand;

/** 通用命令收件箱：Run 与 WorkflowRun 等 owner 共用。 */
@Mapper
public interface RunCommandMapper extends BaseMapper<RunCommand> {

    @Select("SELECT * FROM c_ai_command WHERE owner_type = #{ownerType} AND owner_id = #{ownerId} "
            + "AND status = 'PENDING' ORDER BY created_at")
    List<RunCommand> listPending(@Param("ownerType") String ownerType, @Param("ownerId") String ownerId);

    @Select("SELECT * FROM c_ai_command WHERE id = #{id} AND status = 'PENDING' FOR UPDATE")
    RunCommand lockPending(@Param("id") String id);

    @Select("SELECT * FROM c_ai_command WHERE owner_type = #{ownerType} AND owner_id = #{ownerId} "
            + "AND kind = #{kind} AND idempotency_key = #{idempotencyKey}")
    RunCommand findByIdempotency(@Param("ownerType") String ownerType, @Param("ownerId") String ownerId,
                                 @Param("kind") String kind, @Param("idempotencyKey") String idempotencyKey);

    @Update("UPDATE c_ai_command SET status = 'CONSUMED', consumed_at = #{now} "
            + "WHERE id = #{id} AND status = 'PENDING'")
    int consume(@Param("id") String id, @Param("now") LocalDateTime now);

    @Update("UPDATE c_ai_command SET status = 'CANCELLED', consumed_at = #{now} "
            + "WHERE owner_type = #{ownerType} AND owner_id = #{ownerId} AND status = 'PENDING'")
    int cancelPending(@Param("ownerType") String ownerType, @Param("ownerId") String ownerId,
                      @Param("now") LocalDateTime now);
}
