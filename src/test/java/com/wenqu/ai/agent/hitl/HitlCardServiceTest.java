package com.wenqu.ai.agent.hitl;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.model.ToolApproval;

/**
 * 裁决入口的闭合结果矩阵：卡种 × 决策 × 持有态（DELIVERED / BUSY / NOT_FOUND / 终态 / 越权 / CONTINUED）。
 * 核心断言：任何失败路径都不把卡片误写成终态；BUSY 不改任何状态。
 */
class HitlCardServiceTest {

    private final HitlCardStore store = mock(HitlCardStore.class);
    private final FrameworkSessions framework = mock(FrameworkSessions.class);
    private final HitlCardService service = new HitlCardService(store, framework);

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
    @DisplayName("提问作答：框架投递成功即成功")
    void askAnswerDelivered() {
        givenCard(card("ask-1", "askUser", "u1", "PENDING"));
        List<String> answers = List.of("A", "B");
        when(framework.respondAsk("ask-1", AskAnswerText.toModelText(answers)))
                .thenReturn(HitlDelivery.DELIVERED);

        HitlOutcome out = service.resolveAsk("ask-1",
                HitlCardService.AskDecision.answer(answers), "u1");

        assertThat(out).isEqualTo(HitlOutcome.DELIVERED);
        verify(framework).respondAsk("ask-1", AskAnswerText.toModelText(answers));
        verify(store, never()).markPendingTerminal(any(), anyString());
    }

    @Test
    @DisplayName("提问忽略：与作答同走框架，送「用户未回答」占位句")
    void askIgnoreDeliveredThroughFramework() {
        givenCard(card("ask-1", "askUser", "u1", "PENDING"));
        when(framework.respondAsk("ask-1", AskAnswerText.IGNORED)).thenReturn(HitlDelivery.DELIVERED);

        HitlOutcome out = service.resolveAsk("ask-1", HitlCardService.AskDecision.ignore(), "u1");

        assertThat(out).isEqualTo(HitlOutcome.DELIVERED);
        verify(framework).respondAsk("ask-1", AskAnswerText.IGNORED);
    }

    @Test
    @DisplayName("会话忙：回 BUSY_RETRY，不写 DB、不落孤儿终态")
    void busyKeepsCardUntouched() {
        givenCard(card("ask-1", "askUser", "u1", "PENDING"));
        when(framework.respondAsk(eq("ask-1"), anyString())).thenReturn(HitlDelivery.BUSY);

        HitlOutcome out = service.resolveAsk("ask-1",
                HitlCardService.AskDecision.answer(List.of("A")), "u1");

        assertThat(out).isEqualTo(HitlOutcome.BUSY_RETRY);
        verify(store, never()).markPendingTerminal(any(), anyString());
        verify(store, never()).transition(anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("无主孤儿卡：框架不认时落 INTERRUPTED 并回 GONE")
    void orphanCardIsInterrupted() {
        givenCard(card("ask-1", "askUser", "u1", "PENDING"));
        when(framework.respondAsk(eq("ask-1"), anyString())).thenReturn(HitlDelivery.NOT_FOUND);

        HitlOutcome out = service.resolveAsk("ask-1", HitlCardService.AskDecision.ignore(), "u1");

        assertThat(out).isEqualTo(HitlOutcome.GONE);
        verify(store).markPendingTerminal(List.of("ask-1"), "INTERRUPTED");
    }

    @Test
    @DisplayName("越权与已终态：直接拒绝/幂等返回，不碰框架")
    void forbiddenAndGone() {
        givenCard(card("ask-1", "askUser", "u1", "PENDING"));
        assertThat(service.resolveAsk("ask-1", HitlCardService.AskDecision.ignore(), "u2"))
                .isEqualTo(HitlOutcome.FORBIDDEN);

        givenCard(card("ask-2", "askUser", "u1", "ANSWERED"));
        assertThat(service.resolveAsk("ask-2", HitlCardService.AskDecision.ignore(), "u1"))
                .isEqualTo(HitlOutcome.GONE);

        assertThat(service.resolveAsk("missing", HitlCardService.AskDecision.ignore(), "u1"))
                .isEqualTo(HitlOutcome.NOT_FOUND);
        verify(framework, never()).respondAsk(anyString(), anyString());
        verify(store, never()).markPendingTerminal(any(), anyString());
    }

    @Test
    @DisplayName("CONTINUED 卡：只接受迟到作答；忽略无处生效")
    void continuedCardOnlyAcceptsLateAnswer() {
        givenCard(card("ask-1", "askUser", "u1", "CONTINUED"));
        assertThat(service.resolveAsk("ask-1", HitlCardService.AskDecision.ignore(), "u1"))
                .isEqualTo(HitlOutcome.GONE);
        verify(store, never()).closeContinued(anyString(), anyString());

        when(store.closeContinued("ask-1", "[\"弹窗子表\"]")).thenReturn(true);
        assertThat(service.resolveAsk("ask-1",
                HitlCardService.AskDecision.answer(List.of("弹窗子表")), "u1"))
                .isEqualTo(HitlOutcome.LATE_ANSWER);
        verify(framework, never()).respondAsk(anyString(), anyString());
    }

    @Test
    @DisplayName("工具审批：DELIVERED / BUSY / 卡种不匹配")
    void approvalMatrix() {
        givenCard(card("ap-1", "execute", "u1", "PENDING"));
        when(framework.respond("ap-1", true, null, "session")).thenReturn(HitlDelivery.DELIVERED);
        assertThat(service.resolveApproval("ap-1", true, null, true, "u1"))
                .isEqualTo(HitlOutcome.DELIVERED);

        when(framework.respond("ap-2", false, "不安全", null)).thenReturn(HitlDelivery.BUSY);
        givenCard(card("ap-2", "execute", "u1", "PENDING"));
        assertThat(service.resolveApproval("ap-2", false, "不安全", false, "u1"))
                .isEqualTo(HitlOutcome.BUSY_RETRY);
        verify(store, never()).markPendingTerminal(any(), anyString());

        givenCard(card("ask-9", "askUser", "u1", "PENDING"));
        assertThat(service.resolveApproval("ask-9", true, null, false, "u1"))
                .as("提问卡不能走审批裁决").isEqualTo(HitlOutcome.NOT_FOUND);
    }

    @Test
    @DisplayName("计划卡：修订意见与 outcome 原样送框架")
    void planDecisionDelivered() {
        givenCard(card("plan-1", "planApproval", "u1", "PENDING"));
        when(framework.respondPlanApproval("plan-1", false, "把校验拆出来", "revise"))
                .thenReturn(HitlDelivery.DELIVERED);

        HitlOutcome out = service.resolvePlan("plan-1",
                PlanDecision.of(false, true, false, "把校验拆出来"), "u1");

        assertThat(out).isEqualTo(HitlOutcome.DELIVERED);
        verify(framework).respondPlanApproval("plan-1", false, "把校验拆出来", "revise");

        givenCard(card("plan-2", "planApproval", "u1", "PENDING"));
        when(framework.respondPlanApproval(eq("plan-2"), anyBoolean(), any(), anyString()))
                .thenReturn(HitlDelivery.BUSY);
        assertThat(service.resolvePlan("plan-2", PlanDecision.of(true, false, false, null), "u1"))
                .isEqualTo(HitlOutcome.BUSY_RETRY);
        verify(store, never()).markPendingTerminal(any(), anyString());
        verify(store, never()).transition(anyString(), anyString(), anyString(), isNull());
    }
}
