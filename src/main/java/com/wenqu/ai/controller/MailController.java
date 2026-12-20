package com.wenqu.ai.controller;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.mailapi.MailWebService;
import com.wenqu.ai.vo.notify.MailDeliveryRowVo;
import com.wenqu.ai.vo.notify.MailTestVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 通知外发（邮件）：测试发送与投递台账。
 * <p>本类只做 HTTP 路由；逻辑在 service.mailapi.MailWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/notify/mail")
@RequiredArgsConstructor
@Tag(name = "通知外发", description = "邮件通道测试与投递台账")
public class MailController {

    private final MailWebService webService;

    @Operation(summary = "发送测试邮件",
            description = "发到当前管理员自己的邮箱（个人资料里配置的 email）；失败原因直接返回，便于当场排 SMTP")
    @Permission("config:manage")
    @PostMapping("/test")
    public ResultJson<MailTestVo> test() {
        return webService.test();
    }

    @Operation(summary = "邮件投递台账", description = "status 可选 pending/success/exhausted/skipped；按时间倒序，默认 50 条")
    @Permission("config:read")
    @GetMapping("/deliveries")
    public ResultJson<List<MailDeliveryRowVo>> deliveries(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "limit", required = false, defaultValue = "50") int limit) {
        return webService.deliveries(status, limit);
    }
}
