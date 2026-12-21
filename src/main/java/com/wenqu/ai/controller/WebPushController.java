package com.wenqu.ai.controller;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.WebPushSubscribeRequest;
import com.wenqu.ai.dto.WebPushUnsubscribeRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.webpushapi.WebPushWebService;
import com.wenqu.ai.vo.notify.WebPushConfigVo;
import com.wenqu.ai.vo.notify.WebPushKeysVo;
import com.wenqu.ai.vo.notify.WebPushSubscribeVo;
import com.wenqu.ai.vo.notify.WebPushTestVo;
import com.wenqu.ai.vo.notify.WebPushUnsubscribeVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Web Push 订阅接口：本类只做 HTTP 路由与 DTO 绑定；逻辑在 service.webpushapi.WebPushWebService。 */
@RestController
@RequestMapping("/api/ai/webpush")
@RequiredArgsConstructor
@Tag(name = "Web Push", description = "浏览器系统级推送：订阅设备、退订、发测试；VAPID 密钥走环境变量")
public class WebPushController {

    private final WebPushWebService webService;

    @Operation(summary = "能力与开关", description = "前端据此决定设置页显示什么：平台是否配了密钥、总闸是否开、"
            + "给浏览器的 applicationServerKey（base64url）。未配置时 publicKey 为 null，前端不该尝试订阅")
    @Permission("webpush:manage")
    @GetMapping("/config")
    public ResultJson<WebPushConfigVo> config() {
        return webService.config();
    }

    @Operation(summary = "订阅本机", description = "body: {endpoint, keys:{p256dh, auth}}；同一地址重复提交即刷新。"
            + "归属跟着当前登录用户走（同一浏览器换账号登录不会收到上一个人的通知）")
    @Permission("webpush:manage")
    @PostMapping("/subscribe")
    public ResultJson<WebPushSubscribeVo> subscribe(@RequestBody WebPushSubscribeRequest body,
        HttpServletRequest request) {
        return webService.subscribe(body, request);
    }

    @Operation(summary = "退订本机", description = "body: {endpoint}（本机 PushManager 自己那份订阅的地址）；"
            + "只删本人名下那一行，别人的地址删不动")
    @Permission("webpush:manage")
    @PostMapping("/unsubscribe")
    public ResultJson<WebPushUnsubscribeVo> unsubscribe(@RequestBody WebPushUnsubscribeRequest body) {
        return webService.unsubscribe(body);
    }

    @Operation(summary = "发一条测试推送", description = "给本人所有已订阅设备各发一条，逐台回报 sent/expired/failed"
            + "（同步发送，点一下就知道成不成）")
    @Permission("webpush:manage")
    @PostMapping("/test")
    public ResultJson<WebPushTestVo> test() {
        return webService.test();
    }

    @Operation(summary = "生成一对 VAPID 密钥（仅管理员）", description = "只回显不落库：把 publicKey/privateKey "
            + "贴进 .env 的 AI_VAPID_PUBLIC_KEY / AI_VAPID_PRIVATE_KEY 并重启；多副本必须同一对")
    @Permission("webpush:manage")
    @PostMapping("/keys")
    public ResultJson<WebPushKeysVo> keys(HttpServletRequest request) {
        return webService.keys(request);
    }
}
