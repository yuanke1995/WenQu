package com.wenqu.ai.agentx;

import java.util.ArrayList;
import java.util.List;
import com.wenqu.ai.agentx.turn.TurnPromptAssembler;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.session.AgentSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 会话实例查询与插话/活摘要读取。
 */
@Slf4j
@RequiredArgsConstructor
class FrameworkSessionLookup {

    private final FrameworkSessionStore store;

    /**
     * 按「谁 + 哪条会话」取<b>当前进程内</b>的框架会话实例（只读，不新建、不建实例）。
     *
     * @return null=这条会话当前没有进程内实例
     */
    public AgentSession peek(String userId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        String uid = (userId == null || userId.isBlank()) ? "guest" : userId;
        var h = store.held.get(uid + "|" + sessionId);
        return h == null ? null : h.session();
    }

    /**
     * 取这条会话当前进程里的框架实例（目标同步/验收要往<b>活状态</b>上写）。
     *
     * @return null=这条会话当前不在本进程（重启过/从未在本进程答过）：调用方按「下一轮开跑前
     *         再同步」处理，不报错——框架侧写本来就是每轮覆盖写，不缺这一笔
     */
    public HarnessAgent agentOf(String userId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        String uid = (userId == null || userId.isBlank()) ? "guest" : userId;
        var h = store.held.get(uid + "|" + sessionId);
        return h == null ? null : h.agent();
    }

    /**
     * 这条会话常驻实例的模型引用：插话要按「这一轮能不能读图」决定送不送图片。
     * @return null=这条会话当前没有进程内实例（插话本来也会被框架拒绝）
     */
    public String modelRefOf(String userId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        String uid = (userId == null || userId.isBlank()) ? "guest" : userId;
        var h = store.held.get(uid + "|" + sessionId);
        return h == null ? null : h.modelRef();
    }

    /**
     * 当前进程里活着的框架会话的工具表（系统巡检用）。
     * <p>只读快照，不新建实例：巡检要答的是「这个进程里挂着的会话有没有漏闸」，
     * 为了看一眼就建实例等于凭空多一份状态。
     */
    public List<Toolkit> liveToolkits() {
        List<Toolkit> out = new ArrayList<>();
        for (var h : store.held.values()) {
            if (h.agent() != null && h.agent().getToolkit() != null) {
                out.add(h.agent().getToolkit());
            }
        }
        return out;
    }

    /**
     * 这条会话<b>当前生效</b>的那份框架摘要：只读进程内活实例的框架状态，绝不新建实例。
     *
     * @return null=本进程没有这条会话的活实例，或它当前没有摘要
     */
    public CompactionViews.CompactionSummary liveCompactionSummary(String userId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        String uid = (userId == null || userId.isBlank()) ? "guest" : userId;
        var h = store.held.get(uid + "|" + sessionId);
        if (h == null || h.agent() == null) {
            return null;
        }
        try {
            RuntimeContext ctx = RuntimeContext.builder().userId(uid).sessionId(sessionId).build();
            AgentState state = h.agent().getDelegate().getAgentState(ctx);
            return state == null ? null : CompactionViews.summaryOf(state.contextMutable());
        } catch (Exception e) {
            log.warn("[agentx] 框架活摘要读不出 (session={}): {}", sessionId, e.toString());
            return null;
        }
    }

    /**
     * 把这句话插进此刻正在跑的那一轮。
     * <p>正常执行中走 AgentScope {@code steer}（下一步前生效）；本轮暂停在审批/提问上时，
     * 走框架原生 {@code inject} 写进同一条持久收件箱，等用户答复后的下一步认领。
     *
     * @return 框架的收据号（{@code InputReceipt.inputId}，与 {@code inbox/applied} 里那些 commandId 同源）；
     *         null=这一轮不收插话：进程内没有这条会话的实例（工作流轮、重启后还没在本机答过）、
     *         没有在跑的 run/待答卡、或租约已过期
     */
    public String steer(String userId, String sessionId, String modelText) {
        return steer(userId, sessionId, modelText, null, false);
    }

    /**
     * 带图的插话：图片以 data URL 在<b>内存里</b>拼成多模态消息，不落盘——交付成功之后才由调用方落库，
     * 框架拒收时不能留下孤儿图片文件。
     *
     * @param imageDataUrls 原始 data URL（未落盘）；空/不可读图时退回纯文本插话
     * @param visionCapable 本轮模型能不能读图（判据由装配方注入，与正常轮同一个口径）
     */
    public String steer(String userId, String sessionId, String modelText,
                        List<String> imageDataUrls, boolean visionCapable) {
        AgentSession session = peek(userId, sessionId);
        if (session == null) {
            return null;
        }
        Msg multimodal;
        try {
            multimodal = (visionCapable && imageDataUrls != null && !imageDataUrls.isEmpty())
                    ? TurnPromptAssembler.buildMultimodalMsgFromDataUrls(modelText, imageDataUrls)
                    : null;
        } catch (RuntimeException e) {
            log.info("[agentx] 插话多模态消息构造失败 session={}: {}", sessionId, e.toString());
            return null;
        }
        try {
            return (multimodal != null ? session.steer(List.of(multimodal)) : session.steer(modelText))
                    .inputId();
        } catch (IllegalStateException noActiveTask) {
            return steerAtInteractionWait(session, sessionId, modelText, multimodal);
        } catch (RuntimeException e) {
            // 框架对「没有正在跑的轮」抛 IllegalStateException：这不是失败，是插话时机没赶上，
            // 调用方按「未接受」处理（内容退回输入框），不能让人看到 500
            log.info("[agentx] 插话未被框架会话接收 session={}: {}", sessionId, e.toString());
            return null;
        }
    }

    /**
     * 本轮暂停在审批/提问上时，把插话放进 AgentScope 自己的下一步收件箱。
     *
     * <p>DSH 的 {@code Agent.steer()} 只是写 next-step inbox，不要求此刻有可执行 task；
     * AgentScope 的 {@code AgentSession.steer()} 多了「有活 task 且租约有效」的校验，所以审批挂起时
     * 会抛 {@code No running task accepts steering}。但 AgentScope 的原生 {@code inject} 正是同一套持久
     * SessionInbox 的「下一步 beforeStep 再认领」入口，不校验 task；用户答复后的 resume 下一步会消费它，
     * 并发出 {@code inbox/applied}（我们按收据落 steer 段）。
     *
     * <p>只在 {@code session.pending()} 非空（确实挂着一张待答卡、之后必有下一步）时走这条路；
     * 没有待答卡时不能 inject——那会把话遗留给未来不相干的轮次。
     */
    private String steerAtInteractionWait(AgentSession session, String sessionId, String modelText,
                                          Msg multimodal) {
        try {
            if (session.pending().isEmpty()) {
                log.info("[agentx] 插话未被接收（本轮既没有活 task，也没有待答卡） session={}", sessionId);
                return null;
            }
            AgentSession.InputReceipt receipt = multimodal != null
                    ? session.inject(List.of(multimodal))
                    : session.inject(modelText);
            log.info("[agentx] 本轮暂停在等人处理，插话按 AgentScope 原生 inject 进下一步收件箱 "
                    + "session={} receipt={}", sessionId, receipt.inputId());
            return receipt.inputId();
        } catch (RuntimeException e) {
            log.info("[agentx] 插话在审批/提问挂起期注入失败 session={}: {}", sessionId, e.toString());
            return null;
        }
    }
}
