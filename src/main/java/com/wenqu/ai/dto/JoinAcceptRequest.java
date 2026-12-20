package com.wenqu.ai.dto;
import lombok.Data;
/** 接受租户邀请并注册请求。 */
@Data
public class JoinAcceptRequest {
    private String uid;
    private String username;
    private String password;
    private String email;
}
