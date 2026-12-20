package com.wenqu.ai.vo.user;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/**
 * 新建用户的返回（用户实体全字段）。
 * <p>与列表行不同：新建回包不带角色集与身份绑定（这些字段在列表/分页查询里才补齐），
 * 空值同样带键——与改造前直出实体逐键一致。
 */
@Schema(description = "新建用户的返回（用户实体全字段）")
public record UserCreatedVo(
        @Schema(description = "登录账号（uid）") String uid,
        @Schema(description = "昵称") String username,
        @Schema(description = "通知邮箱（空=不接收邮件外发）") String email,
        @Schema(description = "所属部门 ID（未分配为 null）") String departmentId,
        @Schema(description = "所属租户 ID") String tenantId,
        @Schema(description = "状态：1=启用 0=禁用") Integer status,
        @Schema(description = "连续登录失败次数") Integer loginFailCount,
        @Schema(description = "锁定至（未锁定为 null）") LocalDateTime lockedUntil,
        @Schema(description = "会话代数") Long tokenEpoch,
        @Schema(description = "最近登录时刻（从未登录为 null）") LocalDateTime lastLoginTime,
        @Schema(description = "个人默认聊天模型引用") String defaultModel,
        @Schema(description = "用户级长期记忆开关：1=开 0=关") Integer memoryEnabled,
        @Schema(description = "头像（未设置为 null）") String avatar,
        @Schema(description = "个人侧栏布局偏好（未自定义为 null）") String menuPref,
        @Schema(description = "创建时刻") LocalDateTime createTime,
        @Schema(description = "更新时刻") LocalDateTime updateTime) {
}
