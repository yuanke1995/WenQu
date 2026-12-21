package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Getter;

/** 修改我的资料请求（保留字段出现语义）。 */
@Getter
@Schema(description = "个人资料请求")
public class UserProfileRequest {
    @Schema(description = "显示昵称")
    private Object username;
    @Schema(description = "头像（emoji 或 /ai/images/... 地址）")
    private Object avatar;
    @Schema(description = "请求体中是否显式出现 username 键")
    private boolean usernamePresent;
    @Schema(description = "请求体中是否显式出现 avatar 键")
    private boolean avatarPresent;

    public void setUsername(Object v) { this.username = v;
    this.usernamePresent = true;
    }

    public void setAvatar(Object v) { this.avatar = v;
    this.avatarPresent = true;
    }
}
