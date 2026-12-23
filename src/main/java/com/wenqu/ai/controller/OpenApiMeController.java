package com.wenqu.ai.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.openapi.OpenApi;
import com.wenqu.ai.service.openapime.OpenApiMeWebService;
import com.wenqu.ai.vo.protocol.OpenApiMeVo;
import lombok.RequiredArgsConstructor;

/**
 * 集成方自检：{@code GET /api/ai/v1/me}——一把 Key 到底能干什么、代表谁、被限到多少、跑了多少。
 * <p>本类只做路由与调用；自检视图在 service.openapime.OpenApiMeWebService。
 */
@RestController
@RequiredArgsConstructor
public class OpenApiMeController {

    private final OpenApiMeWebService webService;

    @OpenApi(summary = "API Key 自检：能力范围、发问身份、限流与近 30 天用量")
    @GetMapping("/api/ai/v1/me")
    public OpenApiMeVo me(HttpServletRequest request) {
        return webService.me(request);
    }
}
