package com.wenqu.ai.vo.user;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 成员行（列表/分页/新建共用）。
 * <p>用户属性字段与 {@code c_ai_user} 行一一对应，空值同样带键（前端按「有键无值」判空）；
 * {@code roleExpires} 只在分页查询里出现（列表页不显示临期天数），故只有它按非空下发。
 */
@Schema(description = "成员行（用户实体全字段 + 角色与身份绑定）")
public record UserRowVo(
        @Schema(description = "登录账号（uid）") String uid,
        @Schema(description = "昵称") String username,
        @Schema(description = "通知邮箱（空=不接收邮件外发）") String email,
        @Schema(description = "所属部门 ID（未分配为 null）") String departmentId,
        @Schema(description = "所属租户 ID") String tenantId,
        @Schema(description = "状态：1=启用 0=禁用") Integer status,
        @Schema(description = "连续登录失败次数") Integer loginFailCount,
        @Schema(description = "锁定至（未锁定为 null）") LocalDateTime lockedUntil,
        @Schema(description = "会话代数（改密/强退时 +1，旧令牌随之失效）") Long tokenEpoch,
        @Schema(description = "最近登录时刻（从未登录为 null）") LocalDateTime lastLoginTime,
        @Schema(description = "个人默认聊天模型引用（空=跟随系统全局）") String defaultModel,
        @Schema(description = "用户级长期记忆开关：1=开 0=关") Integer memoryEnabled,
        @Schema(description = "头像（emoji 或图片地址；未设置为 null）") String avatar,
        @Schema(description = "个人侧栏布局偏好（原始 JSON；未自定义为 null）") String menuPref,
        @Schema(description = "创建时刻") LocalDateTime createTime,
        @Schema(description = "更新时刻") LocalDateTime updateTime,
        @Schema(description = "全部角色码") List<String> roles,
        @Schema(description = "主角色码（角色集首个；无角色为 user）") String role,
        @Schema(description = "角色来源明细（角色码 → manual/idp/service）") Map<String, String> roleSources,
        @Schema(description = "临期授权到期时刻（角色码 → ISO 字符串；仅分页查询返回，无临期为不返回）")
        @JsonInclude(JsonInclude.Include.NON_NULL) Map<String, String> roleExpires,
        @Schema(description = "外部身份绑定（首个绑定的认证源与外部标识；未绑定为空数组）") List<IdentityBindingVo> identities) {
}
