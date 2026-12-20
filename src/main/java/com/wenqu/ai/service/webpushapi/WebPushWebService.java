package com.wenqu.ai.service.webpushapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.AdminGuard;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.WebPushSubscribeRequest;
import com.wenqu.ai.dto.WebPushUnsubscribeRequest;
import com.wenqu.ai.service.WebPushNotifier;
import com.wenqu.ai.util.RequestUser;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/** Web Push 配置、订阅/退订、测试与管理员密钥生成编排。 */
@Service
@RequiredArgsConstructor
public class WebPushWebService {

    private final WebPushNotifier webPush;
    private final AdminGuard adminGuard;

    public ResultJson config() {
        Map<String, Object> out = new LinkedHashMap<>();
        boolean ready = webPush.keysReady();
        out.put("configured", ready);
        out.put("enabled", ready && webPush.enabled());
        out.put("publicKey", ready ? webPush.browserPublicKey() : null);
        out.put("devices", webPush.listDevices(RequestUser.uid()));
        return ResultJson.ok(out);
    }

    public ResultJson subscribe(WebPushSubscribeRequest body, HttpServletRequest request) {
        Object keys = body == null ? null : body.getKeys();
        String p256dh = keys instanceof Map<?, ?> m ? str(m.get("p256dh")) : "";
        String auth = keys instanceof Map<?, ?> m ? str(m.get("auth")) : "";
        webPush.subscribe(RequestUser.uid(), str(body == null ? null : body.getEndpoint()),
                p256dh, auth, request.getHeader("User-Agent"));
        return ResultJson.ok(Map.of("subscribed", true, "devices", webPush.listDevices(RequestUser.uid())));
    }

    public ResultJson unsubscribe(WebPushUnsubscribeRequest body) {
        return ResultJson.ok(Map.of("removed",
                webPush.unsubscribe(RequestUser.uid(), str(body == null ? null : body.getEndpoint())),
                "devices", webPush.listDevices(RequestUser.uid())));
    }

    public ResultJson test() {
        return ResultJson.ok(Map.of("results", webPush.sendTest(RequestUser.uid())));
    }

    public ResultJson keys(HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "webpush:manage")) {
            throw new BizException(403, "仅管理员可生成 VAPID 密钥");
        }
        return ResultJson.ok(webPush.generateKeys());
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
