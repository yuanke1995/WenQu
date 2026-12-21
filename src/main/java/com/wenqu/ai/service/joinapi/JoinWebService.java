package com.wenqu.ai.service.joinapi;

import com.wenqu.ai.dto.JoinAcceptRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.service.tenant.TenantInviteService;
import com.wenqu.ai.util.ClientIp;
import com.wenqu.ai.vo.auth.LoginVo;
import com.wenqu.ai.vo.join.JoinPreviewVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;


/** 租户邀请预览与自助注册编排（IP 限流）。 */
@Service
@RequiredArgsConstructor
public class JoinWebService {

    private final TenantInviteService inviteService;
    private final RateLimitService rateLimitService;

    public ResultJson<JoinPreviewVo> preview(String token, HttpServletRequest request) {
        rateLimitService.checkRateLimit("join", "ip:" + ClientIp.of(request));
        return ResultJson.ok(inviteService.preview(token));
    }

    public ResultJson<LoginVo> accept(String token, JoinAcceptRequest body,
                                                  HttpServletRequest request) {
        rateLimitService.checkRateLimit("join", "ip:" + ClientIp.of(request));
        return ResultJson.ok(inviteService.accept(token,
                body == null ? null : body.getUid(),
                body == null ? null : body.getUsername(),
                body == null ? null : body.getPassword(),
                body == null ? null : body.getEmail()), "已加入");
    }
}
