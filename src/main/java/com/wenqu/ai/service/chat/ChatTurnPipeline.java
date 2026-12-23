package com.wenqu.ai.service.chat;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import com.wenqu.ai.service.agents.AskUserTools;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool;
import com.wenqu.ai.thread.ManagedPools;
import lombok.extern.slf4j.Slf4j;

/**
 * 问答流水线线程池协作者：线程池创建/动态扩缩/提交与拒绝兜底，以及启动期工具 schema 预热。
 *
 * <p>从 {@link ChatService} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
@Slf4j
@Component
public class ChatTurnPipeline {

    private final ConfigService configService;
    private final AskUserTools askUserTools;
    private final KnowledgeRetrievalTool knowledgeRetrievalTool;

    /** 问答流水线线程池：图片描述 join/检索/深度思考等重活都在独立线程执行，避免占满 Tomcat 请求线程；
     *   chat.pipelineThreads 可调（保存即生效），队列有界，满时快速失败返回"系统繁忙" */
    private ThreadPoolExecutor pipelineExecutor;

    public ChatTurnPipeline(ConfigService configService, AskUserTools askUserTools,
                            KnowledgeRetrievalTool knowledgeRetrievalTool) {
        this.configService = configService;
        this.askUserTools = askUserTools;
        this.knowledgeRetrievalTool = knowledgeRetrievalTool;
    }

    @PostConstruct
    void initPipeline() {
        syncPipelineSize();
        warmUpToolSchemas();
    }

    @PreDestroy
    void shutdownPipelineExecutor() {
        if (pipelineExecutor != null) {
            pipelineExecutor.shutdownNow();
        }
    }

    /** 提交任务：先同步线程数，队列满等拒绝情况返回 false（调用方负责收束本轮）。 */
    boolean execute(Runnable task) {
        syncPipelineSize();
        try {
            pipelineExecutor.execute(task);
            return true;
        } catch (RejectedExecutionException e) {
            return false;
        }
    }

    /** 当前排队任务数（繁忙拒绝时告知可感知拥堵程度）。 */
    int queueSize() {
        return pipelineExecutor == null ? 0 : pipelineExecutor.getQueue().size();
    }

    /**
     * 启动期单线程预热工具 schema：@Tool 回调的 inputSchema 由 victools/Jackson 首次
     * introspection 时生成，Jackson 对同一类型的并发首采会抛
     * 「Conflicting property-based creators」（record 的 canonical 构造器被两个线程同时收集）。
     * 启动期串行生成一遍，Jackson 的 introspection 缓存填充后，后续并发生成只读缓存。
     */
    private void warmUpToolSchemas() {
        try {
            for (org.springframework.ai.tool.ToolCallback cb :
                    org.springframework.ai.support.ToolCallbacks.from(askUserTools)) {
                cb.getToolDefinition().inputSchema();
            }
            for (org.springframework.ai.tool.ToolCallback cb :
                    org.springframework.ai.support.ToolCallbacks.from(knowledgeRetrievalTool)) {
                cb.getToolDefinition().inputSchema();
            }
            log.info("[TOOL] 工具 schema 预热完成（规避并发首采竞态）");
        } catch (Exception e) {
            log.warn("[TOOL] 工具 schema 预热失败（不影响启动，仅并发首轮有竞态风险）: {}", e.getMessage());
        }
    }

    /** 提交前同步流水线线程数（chat.pipelineThreads，DB 配置保存即生效）。
     *  默认 32：8 线程 + 64 队列在百级并发下第 73 个起直接「系统繁忙」，且深度思考轮占线程
     *  可达 50s——32/200 是 8C16G 单机 100 并发生成目标的起点，压测后可在设置页继续上调 */
    private void syncPipelineSize() {
        int n = Math.max(2, configService.getInt("chat.pipelineThreads", 32));
        if (pipelineExecutor == null) {
            pipelineExecutor = ManagedPools.register("chat-pipeline",
                    new ThreadPoolExecutor(n, n, 0L, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(200), r -> {
                Thread t = new Thread(r, "chat-pipeline");
                t.setDaemon(true);
                return t;
            }, new ThreadPoolExecutor.AbortPolicy()));
            log.info("[Chat] 问答流水线线程池创建: {} 线程", n);
        } else if (n != pipelineExecutor.getCorePoolSize()) {
            pipelineExecutor.setCorePoolSize(n);
            pipelineExecutor.setMaximumPoolSize(n);
            log.info("[Chat] 问答流水线线程数调整为 {}", n);
        }
    }
}
