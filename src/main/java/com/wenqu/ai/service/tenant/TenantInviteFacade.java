package com.wenqu.ai.service.tenant;

import com.wenqu.ai.dto.TenantInviteCreateRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.TenantInviteService;
import com.wenqu.ai.service.TenantOnboardingService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 租户级邀请与首登引导：生成/列出/撤销邀请（租户管理员）、首登引导状态。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class TenantInviteFacade {

    private final TenantInviteService inviteService;
    private final TenantOnboardingService onboardingService;

    public ResultJson<Map<String, Object>> createInvite(TenantInviteCreateRequest body) {
        return ResultJson.ok(inviteService.create(
                body == null ? null : (body.getRoleIds() == null ? "" : body.getRoleIds()),
                body == null ? null : (body.getDeptId() == null ? "" : body.getDeptId()),
                body == null ? null : (body.getEmail() == null ? "" : body.getEmail()),
                body == null ? null : body.getMaxUses(),
                body == null ? null : body.getExpireDays()), "已生成邀请链接");
    }

    public ResultJson<List<Map<String, Object>>> invites() {
        return ResultJson.ok(inviteService.list());
    }

    public void revokeInvite(String id) {
        inviteService.revoke(id);
    }

    public ResultJson<Map<String, Object>> onboarding() {
        return ResultJson.ok(onboardingService.status(RequestUser.uid()));
    }
}
