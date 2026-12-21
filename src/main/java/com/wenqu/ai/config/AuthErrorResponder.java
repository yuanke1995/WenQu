package com.wenqu.ai.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.openapi.OpenApiRegistry;
import com.wenqu.ai.openapi.RequestIdFilter;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 鉴权层的 401 响应出口：平台端点回平台包络，v1 端点回 OpenAI 形状的错误体。
 */
final class AuthErrorResponder {

    private AuthErrorResponder() {
    }

    /**
     * v1 命名空间必须回 OpenAI 形状的错误体。
     * <p>身份解析比访问控制更早，这里过去固定写平台包络，导致「Key 无效 / 代表账号异常」这类
     * 接入期最常见的 401 在 v1 端点上形状与契约不符——SDK 按 {error:{...}} 解析会读空。
     * 判据与 SecurityConfig.accessErrorJson、GlobalExceptionHandler.error 同源（路径前缀），
     * 并在 v1 文案里补上「去哪签 Key、怎么自检」，让集成方不用翻文档就能自己修。</p>
     */
    static boolean reject(HttpServletResponse response, ObjectMapper objectMapper, String msg) throws Exception {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        var attrs = RequestContextHolder.getRequestAttributes();
        var req = attrs instanceof ServletRequestAttributes sra ? sra.getRequest() : null;
        String path = req == null ? "" : req.getRequestURI().substring(req.getContextPath().length());
        if (!path.startsWith(OpenApiRegistry.PREFIX)) {
            response.getWriter().write(objectMapper.writeValueAsString(ResultJson.error(401, msg)));
            return false;
        }
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("message", msg + "；v1 端点需 X-Api-Key 或 Authorization: Bearer sk-…，"
                + "可在「个人设置 → API 密钥」签发，并用 GET "
                + OpenApiRegistry.PREFIX + "me 自检");
        err.put("type", "authentication_error");
        err.put("code", "authentication_error");
        String rid = RequestIdFilter.current();
        err.put("request_id", rid == null ? "" : rid);
        response.getWriter().write(objectMapper.writeValueAsString(Map.of("error", err)));
        return false;
    }
}
