package com.wenqu.ai.agent.hitl;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.run.RunAnswerService;

/** 裁决入口的闭合结果矩阵：卡种 × 决策 × 状态（DELIVERED / BUSY / NOT_FOUND / 终态 / 越权 / CONTINUED）。 */
class HitlCardServiceTest {

    private final HitlCardStore store = mock(HitlCardStore.class);
    private final RunAnswerService runAnswer = mock(RunAnswerService.class);
    private final HitlCardService service = new HitlCardService(store, runAnswer);

    private static ToolApproval card(String id, String tool, String uid, String status) {
        ToolApproval rec = new ToolApproval();
        rec.setId(id);
        rec.setSessionId("s1");
        rec.setUserId(uid);
        rec.setTurnId("t1");
        rec.setToolName(tool);
        rec.setStatus(status);
        return rec;
    }

    private void givenCard(ToolApproval rec) {
        when(store.findApproval(rec.getId())).thenReturn(rec);
    }

    @Test
    @DisplayName("提问作答：RunAnswerService 投递成功即成功")
    void askAnswerDelivered() {
        givenCard(card("ask-1", "askUser", "u1", "PENDING"));
        List<String> answers = List.of("A", "B");
        when(runAnswer.ask("ask-1", AskAnswerText.toModelText(answers), "u1"))
                .thenReturn(HitlOutcome.DELIVERED);

        HitlOutcome out = service.resolveAsk("ask-1",
                HitlCardService.AskDecision.answer(answers), "u1");

        assertThat(out).isEqualTo(HitlOutcome.DELIVERED);
        verify(runAnswer).ask("ask-1", AskAnswerText.toModelText(answers), "u1");
    }

    @Test
    @DisplayName("提问忽略：送「用户未回答」占位句")
    void askIgnoreDelivered() {
        givenCard(card("ask-1", "askUser", "u1", "PENDING"));
        when(runAnswer.ask("ask-1", AskAnswerText.IGNORED, "u1")).thenReturn(HitlOutcome.DELIVERED);

        assertThat(service.resolveAsk("ask-1", HitlCardService.AskDecision.ignore(), "u1"))
                .isEqualTo(HitlOutcome.DELIVERED);
        verify(runAnswer).ask("ask-1", AskAnswerText.IGNORED, "u1");
    }

    @Test
    @DisplayName("会话忙：回 BUSY_RETRY，不写 DB")
    void busyKeepsCardUntouched() {
        givenCard(card("ask-1", "askUser", "u1", "PENDING"));
        when(runAnswer.ask(eq("ask-1"), anyString(), eq("u1"))).thenReturn(HitlOutcome.BUSY_RETRY);

        assertThat(service.resolveAsk("ask-1", HitlCardService.AskDecision.answer(List.of("A")), "u1"))
                .isEqualTo(HitlOutcome.BUSY_RETRY);
        verify(store, never()).markPendingTerminal(any(), anyString());
    }

    @Test
    @DisplayName("越权与已终态：直接拒绝/幂等返回，不碰命令面")
    void forbiddenAndGone() {
        givenCard(card("ask-1", "askUser", "u1", "PENDING"));
        assertThat(service.resolveAsk("ask-1", HitlCardService.AskDecision.ignore(), "u2"))
                .isEqualTo(HitlOutcome.FORBIDDEN);

        givenCard(card("ask-2", "askUser", "u1", "ANSWERED"));
        assertThat(service.resolveAsk("ask-2", HitlCardService.AskDecision.ignore(), "u1"))
                .isEqualTo(HitlOutcome.GONE);

        assertThat(service.resolveAsk("missing", HitlCardService.AskDecision.ignore(), "u1"))
                .isEqualTo(HitlOutcome.NOT_FOUND);
        verify(runAnswer, never()).ask(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("CONTINUED 卡：只接受迟到作答；忽略无处生效")
    void continuedCardOnlyAcceptsLateAnswer() {
        givenCard(card("ask-1", "askUser", "u1", "CONTINUED"));
        assertThat(service.resolveAsk("ask-1", HitlCardService.AskDecision.ignore(), "u1"))
                .isEqualTo(HitlOutcome.GONE);
        when(store.closeContinued("ask-1", "[\"弹窗子表\"]")).thenReturn(true);
        assertThat(service.resolveAsk("ask-1",
                HitlCardService.AskDecision.answer(List.of("弹窗子表")), "u1"))
                .isEqualTo(HitlOutcome.LATE_ANSWER);
        verify(runAnswer, never()).ask(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("工具审批：DELIVERED / BUSY / 卡种不匹配")
    void approvalMatrix() {
        givenCard(card("ap-1", "execute", "u1", "PENDING"));
        when(runAnswer.approval("ap-1", true, null, true, "u1")).thenReturn(HitlOutcome.DELIVERED);
        assertThat(service.resolveApproval("ap-1", true, null, true, "u1"))
                .isEqualTo(HitlOutcome.DELIVERED);

        givenCard(card("ap-2", "execute", "u1", "PENDING"));
        when(runAnswer.approval("ap-2", false, "不安全", false, "u1")).thenReturn(HitlOutcome.BUSY_RETRY);
        assertThat(service.resolveApproval("ap-2", false, "不安全", false, "u1"))
                .isEqualTo(HitlOutcome.BUSY_RETRY);

        givenCard(card("ask-9", "askUser", "u1", "PENDING"));
        assertThat(service.resolveApproval("ask-9", true, null, false, "u1"))
                .isEqualTo(HitlOutcome.NOT_FOUND);
    }

    @Test
    @DisplayName("计划卡：修订意见与 outcome 原样送出")
    void planDecisionDelivered() {
        givenCard(card("plan-1", "planApproval", "u1", "PENDING"));
        when(runAnswer.plan("plan-1", false, "把校验拆出来", "revise", "u1"))
                .thenReturn(HitlOutcome.DELIVERED);

        assertThat(service.resolvePlan("plan-1", PlanDecision.of(false, true, false, "把校验拆出来"), "u1"))
                .isEqualTo(HitlOutcome.DELIVERED);
        verify(runAnswer).plan("plan-1", false, "把校验拆出来", "revise", "u1");
    }
}
