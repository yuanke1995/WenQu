package com.wenqu.ai.service.org;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import com.wenqu.ai.service.user.UserRoleService;

/**
 * 平台级/管理员级通知收件人解析。
 *
 * <p>从 {@link NotificationService} 拆出，负责角色查询、租户过滤与组装失败时的旁路告警。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationRecipientResolver {

    /** 管理员判定（eval.decline 这类平台级预警的收件人范围） */
    private final RoleService roleService;
    /** 用户表（createForAdmins 解析管理员级账号清单） */
    private final UserMapper userMapper;
    /** 多角色表服务（createForAdmins 按角色圈定收件人） */
    private final UserRoleService userRoleService;

    List<String> adminUids(String type, String title) {
        try {
            List<String> codes = roleService.adminCodes();
            if (codes.isEmpty()){ return List.of(); }
            // 收件人按多角色表圈定（c_ai_user_role；任一管理员级角色即收件人）
            List<String> adminUids = userRoleService.uidsWithAnyRole(codes);
            if (adminUids.isEmpty()){ return List.of(); }
            List<User> admins = userMapper.selectList(
                    new LambdaQueryWrapper<User>()
                            .in(User::getUid, adminUids));
            List<String> out = new ArrayList<>();
            for (User u : admins) {
                if (u.getStatus() == null || u.getStatus() != 1){ continue; }
                // 收件人限定在本租户：A 家的事件不该去敲 B 家管理员的铃铛。
                // 未绑定线程（系统任务）保持原语义——它本来就在跨租户做事，此时过滤会把所有通知都吞掉
                String bound = com.wenqu.ai.util.TenantContext.current();
                if (bound != null && !bound.equals(u.getTenantId() == null || u.getTenantId().isBlank()
                        ? com.wenqu.ai.util.TenantContext.DEFAULT_TENANT : u.getTenantId())) { continue; }
                out.add(u.getUid());
            }
            return out;
        } catch (Exception e) {
            log.warn("[NOTIFY] 管理员通知组装失败（不影响主链路）type={} title={} err={}", type, title, e.getMessage());
            return List.of();
        }
    }

    List<String> superadminUids(String type, String title) {
        try {
            List<String> uids = userRoleService.uidsWithAnyRole(List.of("superadmin"));
            if (uids.isEmpty()) {
                log.warn("[NOTIFY] 没有任何平台级账号，这类事件无人可处理 type={} title={}", type, title);
                return List.of();
            }
            List<String> out = new ArrayList<>();
            for (User u : userMapper.selectList(new LambdaQueryWrapper<User>()
                    .in(User::getUid, uids))) {
                if (u.getStatus() == null || u.getStatus() != 1){ continue; }
                out.add(u.getUid());
            }
            return out;
        } catch (Exception e) {
            log.warn("[NOTIFY] 平台级通知组装失败（不影响主链路）type={} title={} err={}", type, title, e.getMessage());
            return List.of();
        }
    }
}
