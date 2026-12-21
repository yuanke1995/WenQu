package com.wenqu.ai.service.tenant;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.TenantOpenInviteAcceptRequest;
import com.wenqu.ai.dto.TenantOpenInviteCreateRequest;
import com.wenqu.ai.service.TenantOpenInviteService;
import com.wenqu.ai.service.TenantOpenInviteService.InviteAccept;
import com.wenqu.ai.service.TenantOpenInviteService.InviteCreate;
import com.wenqu.ai.vo.tenant.TenantInviteLinkVo;
import com.wenqu.ai.vo.tenant.TenantOpenInviteAcceptVo;
import com.wenqu.ai.vo.tenant.TenantOpenInvitePreviewVo;
import com.wenqu.ai.vo.tenant.TenantOpenInviteRowVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 开通邀请链路：平台生成/列出/撤销（仅超管），公开预览与接受。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class TenantOpenInviteFacade {

    private final TenantAccessGuard guard;
    private final TenantOpenInviteService openInviteService;

    public ResultJson<TenantInviteLinkVo> create(TenantOpenInviteCreateRequest body,
                                                   HttpServletRequest request) {
        guard.requireSuper(request);
        return ResultJson.ok(openInviteService.create(new InviteCreate(
                body == null ? null : body.getOrgName(),
                body == null ? null : body.getDesiredId(),
                body == null ? null : body.getContactName(),
                body == null ? null : body.getContactEmail(),
                body == null ? null : body.getNote(),
                body == null ? null : body.getMaxUses(),
                body == null ? null : body.getExpireDays())), "已生成开通邀请");
    }

    public ResultJson<List<TenantOpenInviteRowVo>> list(HttpServletRequest request) {
        guard.requireSuper(request);
        return ResultJson.ok(openInviteService.list());
    }

    public ResultJson<String> revoke(String id, HttpServletRequest request) {
        guard.requireSuper(request);
        openInviteService.revoke(id);
        return ResultJson.ok("已撤销");
    }

    public ResultJson<TenantOpenInvitePreviewVo> preview(String token, HttpServletRequest request) {
        return ResultJson.ok(openInviteService.preview(token, guard.clientIp(request)));
    }

    public ResultJson<TenantOpenInviteAcceptVo> accept(TenantOpenInviteAcceptRequest body, HttpServletRequest request) {
        return ResultJson.ok(openInviteService.accept(new InviteAccept(
                body == null ? null : body.getToken(),
                body == null ? null : body.getOrgName(),
                body == null ? null : body.getDesiredId(),
                body == null ? null : body.getContactName(),
                body == null ? null : body.getEmail(),
                body == null ? null : body.getPassword(),
                guard.clientIp(request))), "已开通");
    }
}
