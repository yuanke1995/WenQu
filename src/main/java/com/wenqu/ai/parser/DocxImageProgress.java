package com.wenqu.ai.parser;

import com.wenqu.ai.parser.DocumentParser.ParseProgress;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 图片识别进度计数器（每张描述完成上报一次；跨线程安全）
 * 进度映射 10→30 区间，desc="识别图片 k/total"
 *
 * <p>从 {@link DocxParser} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
final class DocxImageProgress {
    private final int total;
    private final ParseProgress callback;
    private final AtomicInteger done = new AtomicInteger(0);

    DocxImageProgress(int total, ParseProgress callback) {
        this.total = Math.max(1, total);
        this.callback = callback;
    }

    void done() { done.incrementAndGet(); }

    void report() {
        if (callback == null){ return; }
        int k = Math.min(done.get(), total);
        callback.onProgress(10 + 20 * k / total, "识别图片 " + k + "/" + total);
    }
}
