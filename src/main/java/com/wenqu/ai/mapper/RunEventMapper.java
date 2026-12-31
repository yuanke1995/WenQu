package com.wenqu.ai.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.RunEvent;

/** Run 结构事件日志（持久回放）。 */
@Mapper
public interface RunEventMapper extends BaseMapper<RunEvent> {

    @Select("SELECT * FROM c_ai_run_event WHERE run_id = #{runId} AND seq > #{afterSeq} ORDER BY seq")
    List<RunEvent> listAfter(@Param("runId") String runId, @Param("afterSeq") long afterSeq);

    @Select("SELECT COALESCE(MAX(seq), 0) FROM c_ai_run_event WHERE run_id = #{runId}")
    long maxSeq(@Param("runId") String runId);
}
