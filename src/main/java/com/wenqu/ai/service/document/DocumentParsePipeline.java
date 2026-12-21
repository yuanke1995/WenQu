package com.wenqu.ai.service.document;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 文档解析执行链路：解析 → 分块 → diff 式增量重建 → 向量化 → 附加索引（QA/子块）→ 版本快照 → 收口。
 * 由 {@link ParseQueueService} 的 worker 调用 {@link #runParseTask} 进入；上传/导入只登记任务，见 {@link DocumentIngestService}。
 * <p>
 * 一致性约定：向量化成功后才清理旧块与旧向量；失败只回滚本次新增产物，保留上一版内容可回退。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class DocumentParsePipeline {

    private final DocumentParseParamsSupport paramsSupport;
    private final DocumentParseTaskLauncher taskLauncher;
    private final DocumentImageBackfill imageBackfill;

    /**
     * 解析参数内置默认（知识库弹窗占位符 + 新建库预填的唯一展示源）。
     * <p>全局默认值层已退役（2026-11-14，系统设置不再有「文档解析默认模板」）：
     * 默认值=yml 层 AppProperties（解析读点的 fallback 同源）+ ConfigDefaults 常量，留空=跟随这里的值。
     */
    public Map<String, String> parseParamDefaults() {
        return paramsSupport.parseParamDefaults();
    }

    /**
     * 重解析/上传登记后的任务入口：由 {@link ParseQueueService} 在 worker 线程里调用。
     * 源文件缺失、格式不支持这类问题在这里一次性校验清楚（校验点在解析执行侧，登记侧无权拦）。
     */
    public void runParseTask(String taskId, String docId) throws Exception {
        taskLauncher.runParseTask(taskId, docId);
    }

    /**
     * 解析终态失败的文档收口：由解析队列在任务判 dead 时调用（致命错误，或可重试错误退避耗尽）。
     * <p>
     * 为什么需要它：偶发失败时 {@code processUpload} 会把文档留在「解析中」等队列重试——
     * 若任务最终被判死（不再重试），文档必须同步落到终态，否则用户永远看到「解析中」，
     * 且 {@code tryLockParsing} 的 CAS 会永久拒绝再次重解析（只剩删除能点）。
     * 状态口径与 {@link DocumentParseTaskLauncher} 的预检失败一致：有旧块回退生效、无旧块置失败。
     */
    public void markParseFailed(String docId, String msg) {
        taskLauncher.markParseFailed(docId, msg);
    }

    /**
     * 补齐文档中"无描述"图片（解析时视觉调用失败/超限留下的裸 [图片] 占位）：
     * 后台逐图调视觉模型补描述，成功则回写知识块（[图片]→[图片：描述]）并重新向量化 + 关键词索引同步，
     * 保证图片语义最终全部进入 RAG。仍失败的图保留裸占位（下次触发/重解析再补），全程不阻断主流程。
     */
    public void backfillImageDescriptions(String docId) {
        imageBackfill.backfillImageDescriptions(docId);
    }
}
