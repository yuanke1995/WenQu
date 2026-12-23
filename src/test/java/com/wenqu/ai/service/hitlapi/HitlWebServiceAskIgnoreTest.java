package com.wenqu.ai.service.hitlapi;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.agent.hitl.HitlCardService;
import com.wenqu.ai.agent.hitl.HitlOutcome;
import com.wenqu.ai.dto.HitlAskRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.agents.ToolSpillService;
import com.wenqu.ai.service.chat.ChatService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.hitl.HitlAskAnswerResultVo;

/**
 * 登录端提问卡裁决的协议翻译：忽略与作答走同一个闭合结果，失败文案按结果区分（busy 可重试 vs 已结束）。
 */
class HitlWebServiceAskIgnoreTest {

    private final HitlCardService cards = mock(HitlCardService.class);
    private final HitlWebService service = new HitlWebService(
            mock(ChatService.class), cards, mock(ToolSpillService.class));

    @AfterEach
    void clearUser() {
        RequestUser.clear();
    }

    private static HitlAskRequest ignoreBody() {
        HitlAskRequest body = new HitlAskRequest();
        body.setIgnore(true);
        return body;
    }

    @Test
    @DisplayName("忽略被投递：回「已忽略，智能体将自行判断」")
    void ignoreDelivered() {
        RequestUser.set("u1", null, "user");
        when(cards.resolveAsk(eq("ask-1"), eq(HitlCardService.AskDecision.ignore()), eq("u1")))
                .thenReturn(HitlOutcome.DELIVERED);

        ResultJson<HitlAskAnswerResultVo> res = service.answerAgentAsk("ask-1", ignoreBody());

        assertThat(res.isSuccess()).isTrue();
        assertThat(res.getData().msg()).isEqualTo("已忽略，智能体将自行判断");
    }

    @Test
    @DisplayName("会话忙：提示稍后重试，而不是「提问已结束」")
    void busyTellsRetry() {
        RequestUser.set("u1", null, "user");
        when(cards.resolveAsk(eq("ask-1"), any(), eq("u1"))).thenReturn(HitlOutcome.BUSY_RETRY);

        ResultJson<HitlAskAnswerResultVo> res = service.answerAgentAsk("ask-1", ignoreBody());

        assertThat(res.isSuccess()).isFalse();
        assertThat(res.getMsg()).contains("稍后再点一次");
    }

    @Test
    @DisplayName("已终态/无主卡：回「提问已结束，这次作答没能送达智能体」")
    void goneTellsEnded() {
        RequestUser.set("u1", null, "user");
        when(cards.resolveAsk(eq("ask-gone"), any(), eq("u1"))).thenReturn(HitlOutcome.GONE);

        ResultJson<HitlAskAnswerResultVo> res = service.answerAgentAsk("ask-gone", ignoreBody());

        assertThat(res.isSuccess()).isFalse();
        assertThat(res.getMsg()).isEqualTo("提问已结束，这次作答没能送达智能体");
    }

    @Test
    @DisplayName("迟到作答（CONTINUED）：回 continued=true 由客户端作为用户消息送达")
    void lateAnswerReturnsContinued() {
        RequestUser.set("u1", null, "user");
        HitlAskRequest body = new HitlAskRequest();
        body.setAnswers(java.util.List.of("A"));
        when(cards.resolveAsk(eq("ask-c"), eq(HitlCardService.AskDecision.answer(java.util.List.of("A"))), eq("u1")))
                .thenReturn(HitlOutcome.LATE_ANSWER);

        ResultJson<HitlAskAnswerResultVo> res = service.answerAgentAsk("ask-c", body);

        assertThat(res.isSuccess()).isTrue();
        assertThat(res.getData().continued()).isTrue();
        verify(cards).resolveAsk(eq("ask-c"), any(), eq("u1"));
    }
}
