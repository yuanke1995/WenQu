package com.wenqu.ai.model;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 外部回调订阅：一个智能体可挂多个宿主接收地址，每个订阅独立选事件与来源范围。
 *
 * @author yuanke
 */
@Data
@TableName("c_ai_webhook_subscription")
public class WebhookSubscription {

    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_PAUSED = "paused";

    private String tenantId;
    private String id;
    private String uid;
    private String agentId;
    private String name;
    private String url;
    /** 当前签名密钥（JWE 密文；手写 getter @JsonIgnore 防序列化泄漏） */
    private String secret;
    /** 轮换前的旧密钥（JWE 密文，24h 双签过渡） */
    private String secretPrev;
    private LocalDateTime secretPrevExpire;
    private LocalDateTime secretUpdatedAt;
    /** 订阅事件名 JSON 数组 */
    private String events;
    /** 来源范围 JSON：{"sources":["scheduled","workflow","team","share"]} */
    private String filters;
    /** 自定义请求头 JSON（值 JWE 加密） */
    private String customHeaders;
    private Integer enabled;
    private String status;
    private String pausedReason;
    private Integer consecutiveFailures;
    private LocalDateTime lastSuccessAt;
    private LocalDateTime lastFailureAt;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    /** 密文不进任何 API 响应（手写 getter 压过 Lombok） */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String getSecret() {
        return secret;
    }

    /** 密文不进任何 API 响应 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String getSecretPrev() {
        return secretPrev;
    }

    /** 密文不进任何 API 响应 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String getCustomHeaders() {
        return customHeaders;
    }

    public boolean isSecretSet() {
        return secret != null && !secret.isBlank();
    }
}
