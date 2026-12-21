package com.wenqu.ai.service.workflow;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Component;
import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.wenqu.ai.service.config.ConfigService;
import lombok.RequiredArgsConstructor;

/**
 * 工作流图执行 + run 级硬超时（从 {@code WorkflowService} 抽出）。
 *
 * <p>只做一件事：把编译好的图跑起来，按 {@code workflow.runTimeoutSeconds} 施加墙钟上限。
 * 与工作流编排（谁触发、跑哪份 DSL、终态怎么收口）解耦——那部分留在 {@code WorkflowService}。
 * 抽出的理由：这是「怎么把图跑完且不无限占用」的机制，不是业务规则。
 *
 * <p>超时 0 = 不限制（直接同步调用，不多付一次线程切换）；&gt;0 时把图调用丢进独立线程池、
 * 主线程带时限等待，超时 cancel(true) 中断执行线程并抛 {@link RunTimeoutException}。
 * 图内部跑在框架的 reactor 调度上，中断能解开「主线程阻塞等待」这一层；真正的长任务
 * （LLM/HTTP/子智能体）各有节点级超时兜底，不会无限占用公共池。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class WorkflowGraphRunner {

    /**
     * run 级执行线程池（硬超时用）：cached + daemon，并发量 = 同时在跑的工作流数，线程随用随建、空闲即回收。
     */
    private static final ExecutorService RUN_POOL =
            Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "wf-run");
                t.setDaemon(true);
                return t;
            });

    private final ConfigService configService;

    /**
     * 执行图（run 硬超时）：{@code workflow.runTimeoutSeconds} &gt; 0 时把图调用丢进独立线程池、
     * 主线程带时限等待——超时 cancel(true) 中断执行线程并抛 {@link RunTimeoutException}。
     */
    public Optional<OverAllState> invoke(CompiledGraph compiled) throws Exception {
        int timeoutSeconds = configService.getInt("workflow.runTimeoutSeconds", 0);
        if (timeoutSeconds <= 0) {
            return compiled.invoke(Map.of());
        }
        Future<Optional<OverAllState>> future = RUN_POOL.submit(() -> compiled.invoke(Map.of()));
        try {
            return future.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException te) {
            future.cancel(true);
            throw new RunTimeoutException(timeoutSeconds);
        } catch (ExecutionException ee) {
            Throwable c = ee.getCause() != null ? ee.getCause() : ee;
            throw c instanceof Exception ex ? ex : ee;
        }
    }

    /** run 级超时信号（内部用）：带超时秒数，收口处转 timeout 终态。 */
    public static final class RunTimeoutException extends RuntimeException {
        final int seconds;

        RunTimeoutException(int seconds) {
            super("run timeout: " + seconds + "s");
            this.seconds = seconds;
        }

        /** 超时秒数（非超时异常返回 0）。 */
        public static int secondsOf(RuntimeException e) {
            return e instanceof RunTimeoutException rt ? rt.seconds : 0;
        }

        /** 是否 run 级超时。 */
        public static boolean is(RuntimeException e) {
            return e instanceof RunTimeoutException;
        }
    }
}
