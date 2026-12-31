package com.wenqu.ai.model;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 通用命令收件箱：answer / stop / steer / resume，按 owner_type + owner_id 寻址。 */
@Data
@TableName("c_ai_command")
public class RunCommand {

    @TableId(type = IdType.INPUT)
    private String id;

    private String ownerType;

    private String ownerId;

    private String kind;

    private String payloadJson;

    private String idempotencyKey;

    private String status;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime consumedAt;
}
