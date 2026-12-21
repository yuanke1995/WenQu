package com.wenqu.ai.service.qaapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.QaFeedbackRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.service.ops.DashboardService;
import com.wenqu.ai.service.knowledge.QaLogService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.qa.QaActionsVo;
import com.wenqu.ai.vo.qa.QaAlertsVo;
import com.wenqu.ai.vo.qa.QaBadCaseRowVo;
import com.wenqu.ai.vo.qa.QaSummaryVo;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 回答反馈与数据看板编排。 */
@Service
@RequiredArgsConstructor
public class QaWebService {

    private final QaLogService qaLogService;
    private final DashboardService dashboardService;
    private final MessageMapper messageMapper;
    private final SessionService sessionService;

    public ResultJson<String> feedback(QaFeedbackRequest body) {
        String messageId = body == null || body.getMessageId() == null
                ? null : String.valueOf(body.getMessageId());
        if (messageId == null || messageId.isBlank()) {
            throw new BizException("缺少 messageId");
        }
        int rating = body.getRating() == null ? 0 : Integer.parseInt(String.valueOf(body.getRating()));
        String text = body.getFeedbackText() == null ? null : String.valueOf(body.getFeedbackText());
        Message msg = messageMapper.selectByIdIgnoreDeleted(messageId);
        if (msg == null) {
            throw new BizException(404, "消息不存在或已过撤销期");
        }
        sessionService.assertOwned(msg.getSessionId(), RequestUser.uid());
        qaLogService.feedback(messageId, rating, text);
        return ResultJson.ok("感谢反馈");
    }

    public ResultJson<List<QaBadCaseRowVo>> badCases(Integer limit) {
        return ResultJson.ok(qaLogService.listBadCases(limit));
    }

    public ResultJson<QaSummaryVo> analytics(Integer range) {
        return ResultJson.ok(dashboardService.summary(range));
    }

    public ResultJson<QaActionsVo> actions(Integer range) {
        return ResultJson.ok(dashboardService.actions(range));
    }

    public ResultJson<QaAlertsVo> alerts() {
        return ResultJson.ok(dashboardService.alerts());
    }
}
