package com.wenqu.ai.service.mailapi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.mapper.MailDeliveryMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.MailDelivery;
import com.wenqu.ai.model.User;
import com.wenqu.ai.service.ops.MailDispatchService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.notify.MailDeliveryRowVo;
import com.wenqu.ai.vo.notify.MailTestVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/** 邮件通道测试与投递台账查询。 */
@Service
@RequiredArgsConstructor
public class MailWebService {

    private static final int PAGE_MAX = 200;

    private final MailDispatchService mailDispatch;
    private final UserMapper userMapper;
    private final MailDeliveryMapper deliveryMapper;

    public ResultJson<MailTestVo> test() {
        String uid = RequestUser.uid();
        User u = uid == null ? null : userMapper.selectById(uid);
        String email = u == null ? null : u.getEmail();
        if (email == null || email.isBlank()) {
            return ResultJson.error("当前账号还没有配置邮箱地址，请先在成员管理里补上你的邮箱");
        }
        String html = "<div style=\"font-family:-apple-system,'PingFang"
                + " SC',sans-serif;font-size:13px;line-height:1.8\">"
                + "<p>这是一封来自问渠的测试邮件。</p>"
                + "<p>收到它说明 SMTP 配置可用。此后平台产生的待处理与失败类通知，会按个人设置 → 通知偏好里的勾选投递到该邮箱。</p>"
                + "</div>";
        mailDispatch.sendTest(email, "问渠 · 邮件通道测试", html);
        return ResultJson.ok(new MailTestVo(email), "测试邮件已发送");
    }

    public ResultJson<List<MailDeliveryRowVo>> deliveries(String status, int limit) {
        int size = Math.min(Math.max(limit, 1), PAGE_MAX);
        List<MailDelivery> rows = deliveryMapper.selectList(new LambdaQueryWrapper<MailDelivery>()
                .eq(status != null && !status.isBlank(), MailDelivery::getStatus, status)
                .orderByDesc(MailDelivery::getCreateTime)
                .last("LIMIT " + size));
        List<MailDeliveryRowVo> out = new ArrayList<>();
        for (MailDelivery d : rows) {
            out.add(new MailDeliveryRowVo(
                    d.getId(), d.getUid(), d.getToAddr(), d.getSubject(),
                    d.getNotifyType() == null ? "" : d.getNotifyType(), d.getStatus(),
                    d.getAttempts() == null ? 0 : d.getAttempts(),
                    d.getLastError() == null ? "" : d.getLastError(),
                    d.getCreateTime() == null ? "" : d.getCreateTime().toString()));
        }
        return ResultJson.ok(out);
    }
}
