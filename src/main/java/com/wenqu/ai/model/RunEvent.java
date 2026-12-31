package com.wenqu.ai.model;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** Run 结构事件（持久回放；token 增量不入本表，走 Redis 短期流）。 */
@Data
@TableName("c_ai_run_event")
public class RunEvent {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String runId;

    private Long seq;

    private String eventType;

    private String payloadJson;

    private Integer schemaVersion;

    private LocalDateTime createdAt;
}
