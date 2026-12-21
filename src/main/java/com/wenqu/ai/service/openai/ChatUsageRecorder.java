package com.wenqu.ai.service.openai;

import java.util.function.Supplier;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import com.wenqu.ai.service.model.ModelQuotaService;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.ops.UsageLedgerService;
import com.wenqu.ai.util.TokenCounter;
import com.wenqu.ai.util.UsageAccumulator;
import com.wenqu.ai.util.UsageAttr;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.SignalType;

/**
 * 聊天推理调用出口的用量台账记账与额度恢复标记（非流式 + 流式）。
 */
@Slf4j
public final class ChatUsageRecorder {

    private final UsageLedgerService usageLedger;
    private final ModelQuotaService quotaService;
    private final ChatQuotaEnforcer quotaEnforcer;

    ChatUsageRecorder(UsageLedgerService usageLedger, ModelQuotaService quotaService,
                      ChatQuotaEnforcer quotaEnforcer) {
        this.usageLedger = usageLedger;
        this.quotaService = quotaService;
        this.quotaEnforcer = quotaEnforcer;
    }

    /** 非流式调用收口：成功恢复额度标记 + 记一行用量 */
    void recordCall(ModelRegistryService.ModelRoute route, String modelRef, ChatResponse resp) {
        // 调用成功 = 该供应商已恢复（清掉可能残留的额度标记，让它重新可选）
        quotaService.markRecovered(route.providerId());
        // 记账必须在路由出口做：这里是全平台 LLM 请求的唯一必经点，任何新增调用方
        // （工作流节点、工具、未来的×××）都不可能绕过，天然不会因为漏改而丢账
        try {
            usageLedger.recordCall(UsageAttr.current(), modelRef,
                    resp.getMetadata() == null ? null : resp.getMetadata().getUsage());
        } catch (Exception e) {
            log.warn("[UsageLedger] 非流式用量记账异常（不影响本次调用）: {}", e.getMessage());
        }
    }

    /**
     * 流式调用装修：逐轮累加 usage 后于链路终止（含取消/报错）时统一记一行；
     * 额度错误在链路内识别并转成可行动文案，正常收尾时清除额度标记。
     */
    Flux<ChatResponse> wrapStream(Supplier<Flux<ChatResponse>> upstream, Prompt rewritten,
                                  String modelRef, ModelRegistryService.ModelRoute route) {
        return Flux.defer(() -> {
            // 每订阅一个累加器：多次订阅互不串账
            UsageAccumulator acc = new UsageAccumulator();
            UsageAttr.Attr[] holder = new UsageAttr.Attr[1];
            // 是否已收到过输出块：只有完整走完才谈得上"调用成功、可清除额度标记"，
            // 中途报错/被取消都不算（网关可能已扣费但本轮没成，不能据此认为额度恢复）
            boolean[] gotOutput = new boolean[1];
            // 已收到的输出文本（取消时的中断估算用）
            StringBuilder received = new StringBuilder();
            return upstream.get()
                    .doOnEach(signal -> {
                        // 归属只能从上 ContextView 取（ThreadLocal 在 netty 线程不可见）
                        if (holder[0] == null){ holder[0] = UsageAttr.resolve(signal.getContextView()); }
                        if (!signal.isOnNext()){ return; }
                        ChatResponse r = signal.get();
                        if (r == null){ return; }
                        if (r.getResult() != null && r.getResult().getOutput() != null
                                && r.getResult().getOutput().getText() != null) {
                            received.append(r.getResult().getOutput().getText());
                            gotOutput[0] = true;
                        }
                        if (r.getMetadata() == null){ return; }
                        acc.accept(r.getMetadata().getId(), r.getMetadata().getUsage());
                    })
                    .doOnError(err -> {
                        // 额度不足在此登记并转成可行动文案——流式错误经 Reactor 冒泡，
                        // 不在这里拦就会一路裸奔到 ChatService 的通用兜底（用户只看到"请稍后重试"）
                        throw quotaEnforcer.quotaAware(err, route, modelRef);
                    })
                    .doOnComplete(() -> {
                        // 正常收尾 = 该供应商可用，清除可能残留的额度标记
                        if (gotOutput[0]){ quotaService.markRecovered(route.providerId()); }
                    })
                    .doFinally(sig -> {
                        try {
                            UsageAttr.Attr attr = holder[0] != null ? holder[0] : UsageAttr.current();
                            // 中断兜底：usage 只随流末块下发，取消（ESC 停止/断开/护栏截断）后永远收不到，
                            // 但已下发内容供应商照单计费——漏记就是台账与账单的整轮缺口。
                            // 只要收到过输出块（请求确实被网关处理）就按实际下发内容估算入账；usage 已到达
                            // （acc 非空）仍以网关真实值入账。报错路径不估算：网关 5xx 通常不计费。
                            if (acc.isEmpty() && sig == SignalType.CANCEL && !received.isEmpty()) {
                                usageLedger.recordEstimated(attr, modelRef,
                                        TokenCounter.estimate(OpenAiPromptSupport.requestText(rewritten)),
                                        TokenCounter.estimate(received.toString()));
                            } else {
                                usageLedger.recordStream(attr, modelRef, acc);
                            }
                        } catch (Exception e) {
                            log.warn("[UsageLedger] 流式用量记账异常（不影响本次调用）: {}", e.getMessage());
                        }
                    });
        });
    }
}
