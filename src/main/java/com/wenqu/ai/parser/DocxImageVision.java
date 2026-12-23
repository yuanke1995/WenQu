package com.wenqu.ai.parser;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.agents.VisionService;
import com.wenqu.ai.thread.ManagedPools;
import lombok.extern.slf4j.Slf4j;

/**
 * Docx 图片视觉描述并发协作者：有界线程池 + 动态并发信号量，负责提交描述任务与降级兜底。
 *
 * <p>从 {@link DocxParser} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
@Slf4j
@Component
public class DocxImageVision {

    private final VisionService visionService;
    private final ExecutorService visionExecutor;
    /** 图片描述并发限流（容量随配置动态调整，保存即生效） */
    private volatile Semaphore visionSemaphore;
    /** 上次生效的图片描述并发数（判断配置是否变化；不能用 availablePermits——运行期许可被占会误判触发重建） */
    private volatile int visionConcurrency;

    public DocxImageVision(AppProperties properties, VisionService visionService) {
        this.visionService = visionService;
        int initC = Math.max(1, properties.getVision().getConcurrency());
        this.visionConcurrency = initC;
        this.visionSemaphore = new Semaphore(initC);
        // 有界线程池（替代 cached：图片多时 cached 会为每张图建阻塞线程，线程数随图片数膨胀）
        // CallerRunsPolicy：队列满时由提交线程（doc-parse）直接执行 → 天然背压，任务不丢、不降级无描述；
        // 并发仍由信号量限流（c 个许可），不会无界堆积内存
        this.visionExecutor = ManagedPools.register("vision-desc",
                new ThreadPoolExecutor(initC, initC, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(Math.max(4, initC * 2)), r -> {
            Thread t = new Thread(r, "vision-desc");
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.CallerRunsPolicy()));
    }

    /** 动态并发信号量：配置变更时重建（保存即生效）；以配置值判断而非 availablePermits，避免运行期误判 */
    private Semaphore visionSemaphore() {
        int want = Math.max(1, ConfigDefaults.VISION_CONCURRENCY);
        if (want != visionConcurrency) {
            synchronized (this) {
                if (want != visionConcurrency) {
                    log.info("[DocxParser] 图片描述并发调整: {} -> {}", visionConcurrency, want);
                    visionSemaphore = new Semaphore(want);
                    visionConcurrency = want;
                }
            }
        }
        return visionSemaphore;
    }

    /** 停止图片描述线程池。 */
    void shutdown() {
        visionExecutor.shutdown();
    }

    /**
     * 限流后提交视觉描述任务；线程池拒绝时释放许可并降级为无描述。
     *
     * @throws InterruptedException 等待并发许可被中断（由调用方保中断标记）
     */
    CompletableFuture<String> describe(byte[] bytes, String ext, String docId,
                                       DocxImageProgress imageProgress) throws InterruptedException {
        // 并发限流（动态信号量，保存即生效）
        Semaphore sem = visionSemaphore();
        sem.acquire();
        CompletableFuture<String> descFuture = submitDescribe(bytes, ext, sem, docId);
        attachProgress(descFuture, imageProgress);
        return descFuture;
    }

    /** 提交视觉描述任务；线程池拒绝时释放许可并降级为无描述。 */
    private CompletableFuture<String> submitDescribe(byte[] bytes, String ext, Semaphore sem, String docId) {
        try {
            // 引用必须在提交线程（解析线程）捕获：模型引用是 ThreadLocal，
            // vision-desc 池线程直接读为空，会把「上传时指定/按库绑定」的模型当成未绑定而跳过描述
            String descRef = visionService.currentDescRef();
            return CompletableFuture.supplyAsync(
                    () -> {
                        try {
                            return visionService.describeWithRef(bytes, ext, descRef);
                        } finally {
                            sem.release();
                        }
                    }, visionExecutor);
        } catch (RejectedExecutionException e) {
            // 兜底（正常不会触发：executor 用 CallerRunsPolicy 背压，队列满由提交线程自己执行）；
            // 极端情况（如线程池已 shutdown）才走这里：释放许可并降级为无描述（图片仍落盘展示，不阻断解析）
            sem.release();
            log.warn("[{}] 图片描述任务被拒绝，该图降级为无描述", docId);
            return CompletableFuture.completedFuture(null);
        }
    }

    /** 图片识别进度：每张描述完成（成功/失败均计数）上报一次。 */
    private static void attachProgress(CompletableFuture<String> descFuture, DocxImageProgress imageProgress) {
        if (imageProgress != null) {
            final DocxImageProgress p = imageProgress;
            descFuture.whenComplete((d, ex) -> {
                p.done();
                p.report();
            });
        }
    }
}
