package com.wenqu.ai.model;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 配额覆盖策略：对某租户 / 某主体（用户 / API Key / 分享）的单个维度覆盖上限。
 * <p>稀疏覆盖：没写的维度继承上层（租户覆盖 → 平台默认）；{@code limitValue=0} 表示不限。
 */
@Data
@TableName("c_ai_quota_policy")
public class QuotaPolicy {

    @TableId(type = IdType.ASSIGN_UUID)
    private String id;

    private String tenantId;

    /** 主体类型：tenant / user / api_key / share */
    private String subjectType;

    /** 主体 ID（tenant 级时等于租户 ID） */
    private String subjectId;

    /** 配额维度（rate.chat / concurrency.run / suspended.run …） */
    private String dimension;

    /** 上限；0=不限 */
    private Integer limitValue;

    /** 速率窗口（秒）；NULL=平台默认 */
    private Integer windowSeconds;

    private String updatedBy;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
