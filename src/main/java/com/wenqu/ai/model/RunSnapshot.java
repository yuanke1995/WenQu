package com.wenqu.ai.model;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** Run 快照检查点：与 /chat/resume 快照字段对齐，用于刷新/重连重建界面。 */
@Data
@TableName("c_ai_run_snapshot")
public class RunSnapshot {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String runId;

    private Long seq;

    private String snapshotJson;

    private LocalDateTime createdAt;
}
