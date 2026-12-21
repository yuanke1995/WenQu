package com.wenqu.ai.service.webpushapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.AdminGuard;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.WebPushSubscribeRequest;
import com.wenqu.ai.dto.WebPushUnsubscribeRequest;
import com.wenqu.ai.service.ops.WebPushNotifier;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.notify.WebPushConfigVo;
import com.wenqu.ai.vo.notify.WebPushKeysVo;
import com.wenqu.ai.vo.notify.WebPushSubscribeVo;
import com.wenqu.ai.vo.notify.WebPushTestVo;
import com.wenqu.ai.vo.notify.WebPushUnsubscribeVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;

/** Web Push 配置、订阅/退订、测试与管理员密钥生成编排。 */
@Service
@RequiredArgsConstructor
public class WebPushWebService {

    private final WebPushNotifier webPush;
    private final AdminGuard adminGuard;

    public ResultJson<WebPushConfigVo> config() {
        boolean ready = webPush.keysReady();
        return ResultJson.ok(new WebPushConfigVo(
                ready,
                ready && webPush.enabled(),
                ready ? webPush.browserPublicKey() : null,
                webPush.listDevices(RequestUser.uid())));
    }

    public ResultJson<WebPushSubscribeVo> subscribe(WebPushSubscribeRequest body, HttpServletRequest request) {
        Object keys = body == null ? null : body.getKeys();
        String p256dh = keys instanceof Map<?, ?> m ? str(m.get("p256dh")) : "";
        String auth = keys instanceof Map<?, ?> m ? str(m.get("auth")) : "";
        webPush.subscribe(RequestUser.uid(), str(body == null ? null : body.getEndpoint()),
                p256dh, auth, request.getHeader("User-Agent"));
        return ResultJson.ok(new WebPushSubscribeVo(true, webPush.listDevices(RequestUser.uid())));
    }

    public ResultJson<WebPushUnsubscribeVo> unsubscribe(WebPushUnsubscribeRequest body) {
        return ResultJson.ok(new WebPushUnsubscribeVo(
                webPush.unsubscribe(RequestUser.uid(), str(body == null ? null : body.getEndpoint())),
                webPush.listDevices(RequestUser.uid())));
    }

    public ResultJson<WebPushTestVo> test() {
        return ResultJson.ok(new WebPushTestVo(webPush.sendTest(RequestUser.uid())));
    }

    public ResultJson<WebPushKeysVo> keys(HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "webpush:manage")) {
            throw new BizException(403, "仅管理员可生成 VAPID 密钥");
        }
        return ResultJson.ok(webPush.generateKeys());
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
