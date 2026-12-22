package com.wenqu.ai.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.chatidentityapi.ChatIdentityWebService;
import com.wenqu.ai.vo.identity.MeVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 当前身份与权限（/auth/me）。
 * <p>本类只做 HTTP 路由；身份/菜单/租户聚合在 service.chatidentityapi.ChatIdentityWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "身份与菜单", description = "当前登录身份、权限、租户与可见菜单树")
public class ChatIdentityController {

    private final ChatIdentityWebService webService;

    @Operation(summary = "当前身份与权限", description = "返回当前登录用户（uid/username/role/departmentId）、是否管理员（admin）"
            + "与可见菜单树（menus，按角色绑定下发，前端侧边栏数据源）")
    @GetMapping("/auth/me")
    public ResultJson<MeVo> authMe(HttpServletRequest httpRequest) {
        return webService.authMe(httpRequest);
    }
}
