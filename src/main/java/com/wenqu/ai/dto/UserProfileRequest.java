package com.wenqu.ai.dto;

import lombok.Getter;

/** 修改我的资料请求（保留字段出现语义）。 */
@Getter
public class UserProfileRequest {
    private Object username;
    private Object avatar;
    private boolean usernamePresent;
    private boolean avatarPresent;

    public void setUsername(Object v) { this.username = v; this.usernamePresent = true; }
    public void setAvatar(Object v) { this.avatar = v; this.avatarPresent = true; }
}
