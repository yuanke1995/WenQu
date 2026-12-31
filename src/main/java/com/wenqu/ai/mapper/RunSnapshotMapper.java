package com.wenqu.ai.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wenqu.ai.model.RunSnapshot;

/** Run 快照检查点。 */
@Mapper
public interface RunSnapshotMapper extends BaseMapper<RunSnapshot> {

    @Select("SELECT * FROM c_ai_run_snapshot WHERE run_id = #{runId} ORDER BY seq DESC LIMIT 1")
    RunSnapshot latest(@Param("runId") String runId);

    @Select("SELECT * FROM c_ai_run_snapshot WHERE run_id = #{runId} AND seq <= #{seq} "
            + "ORDER BY seq DESC LIMIT 1")
    RunSnapshot latestAtOrBefore(@Param("runId") String runId, @Param("seq") long seq);

    @Insert("INSERT INTO c_ai_run_snapshot (run_id, seq, snapshot_json, created_at) "
            + "VALUES (#{runId}, #{seq}, #{snapshotJson}, #{createdAt}) "
            + "ON DUPLICATE KEY UPDATE snapshot_json = VALUES(snapshot_json), "
            + "created_at = VALUES(created_at)")
    int upsert(RunSnapshot snapshot);
}
