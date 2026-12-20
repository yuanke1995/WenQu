package com.wenqu.ai.controller;

import com.wenqu.ai.dto.JoinAcceptRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.joinapi.JoinWebService;
import com.wenqu.ai.vo.auth.LoginVo;
import com.wenqu.ai.vo.join.JoinPreviewVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;


/** 租户邀请落地页：本类只做 HTTP 路由与 DTO 绑定；限流与邀请逻辑在 service.joinapi.JoinWebService。 */
@RestController
@RequestMapping("/api/ai/join")
@RequiredArgsConstructor
@Tag(name = "租户邀请", description = "邀请链接预览与自助注册（免登录）")
public class JoinController {

    private final JoinWebService webService;

    @Operation(summary = "邀请预览", description = "返回租户品牌、邀请人、预选角色与有效期；无效/过期/用尽一律明确报错")
    @GetMapping("/{token}")
    public ResultJson<JoinPreviewVo> preview(@PathVariable("token") String token, HttpServletRequest request) {
        return webService.preview(token, request);
    }

    @Operation(summary = "接受邀请并注册",
            description = "{\"uid\":\"登录账号\",\"username\":\"显示名\",\"password\":\"密码\"}；成功后直接返回登录令牌")
    @PostMapping("/{token}")
    public ResultJson<LoginVo> accept(@PathVariable("token") String token,
                                                  @RequestBody JoinAcceptRequest body,
                                                  HttpServletRequest request) {
        return webService.accept(token, body, request);
    }
}
