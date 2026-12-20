package com.wenqu.ai.vo.identity;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 当前登录身份与可见菜单（{@code /auth/me}）。
 * <p>两种形状：用户行存在时给 {@link Present}（含头像/邮箱/部门等，值可为 null 但键在）；
 * 用户行不存在时（游客会话的系统账号等）只给 {@link Minimal}——与改造前逐键一致。
 */
@Schema(description = "当前登录身份与可见菜单")
public sealed interface MeVo permits MeVo.Minimal, MeVo.Present {

    /** 用户行不存在：只有账号、管理员位、菜单与租户信息。 */
    @Schema(description = "当前登录身份（用户行不存在时）")
    record Minimal(
            @Schema(description = "登录账号（uid）") String user,
            @Schema(description = "是否管理员") boolean admin,
            @Schema(description = "当前身份可见的侧栏菜单树") List<MenuNodeVo> menus,
            @Schema(description = "当前租户 ID") String tenant,
            @Schema(description = "当前租户显示名") String tenantName,
            @Schema(description = "部署档位：standard=标准版 / enterprise=企业版") String profile,
            @Schema(description = "是否平台超级管理员（跨租户运维视角）") boolean superadmin) implements MeVo {
    }

    /** 用户行存在：在 {@link Minimal} 之上补用户属性（空值同样带键）。 */
    @Schema(description = "当前登录身份（用户行存在时）")
    record Present(
            @Schema(description = "登录账号（uid）") String user,
            @Schema(description = "用户 uid") String uid,
            @Schema(description = "昵称（仅展示，不参与登录）") String username,
            @Schema(description = "头像地址（未设置为 null）") String avatar,
            @Schema(description = "邮箱（未设置为 null）") String email,
            @Schema(description = "主角色码（无角色为 null）") String role,
            @Schema(description = "全部角色码（无角色为 null）") List<String> roles,
            @Schema(description = "所属部门 ID（未设置为 null）") String departmentId,
            @Schema(description = "是否管理员") boolean admin,
            @Schema(description = "当前身份可见的侧栏菜单树") List<MenuNodeVo> menus,
            @Schema(description = "当前租户 ID") String tenant,
            @Schema(description = "当前租户显示名") String tenantName,
            @Schema(description = "部署档位：standard=标准版 / enterprise=企业版") String profile,
            @Schema(description = "是否平台超级管理员（跨租户运维视角）") boolean superadmin) implements MeVo {
    }
}
