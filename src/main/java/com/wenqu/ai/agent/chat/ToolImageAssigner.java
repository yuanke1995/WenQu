package com.wenqu.ai.agent.chat;

import com.wenqu.ai.service.retrieval.HybridRetrievalService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 工具命中来源的图片编号协作者：把命中块的图片 URL 并入本轮全局图片编号体系，
 * 并按块原文的 [图片] 占位对齐视觉描述。
 *
 * <p>从 {@link TurnSourceRegistry} 拆出，收敛单类复杂度与耦合。
 *
 * @author yuanke
 */
final class ToolImageAssigner {

    /** 入库原文里的图片占位：[图片] 或 [图片：描述]（尚未编号；填充上下文时替换成编号形态） */
    static final Pattern IMG_PLACEHOLDER_PATTERN = Pattern.compile("\\[图片(：.*?)?\\]");

    /** 调用方持有的 sources 锁（遍历 imgIndex 时必须持锁） */
    private final Object lock;
    private final Map<Integer, String> imgIndex;
    private final Map<Integer, String> imgDescIndex;

    ToolImageAssigner(Object lock, Map<Integer, String> imgIndex, Map<Integer, String> imgDescIndex) {
        this.lock = lock;
        this.imgIndex = imgIndex;
        this.imgDescIndex = imgDescIndex;
    }

    /**
     * 来源图片并入全局编号：URL 去重（全局一张图一个编号），编号延续 imgIndex.size()+1。
     * <p><b>调用方必须持有 {@code sources} 锁</b>：本方法要遍历 imgIndex，而并发工具调用会同时写它。
     * 锁外遍历 {@code imgIndex.values()} 会抛 {@code ConcurrentModificationException}，
     * 使该路工具结果整条变成错误。
     * <p>SSE 发送不在这里做（签名与网络写不应持锁），由调用方在锁外以
     * {@link TurnSourceRegistry#publishImageEvent()} 发全量清单。
     *
     * @return 本次命中的图片编号，以及是否真的新增了图片（决定要不要重发 image 事件）
     */
    Assignment assign(HybridRetrievalService.Hit h) {
        List<String> urls = h.images();
        if (urls == null || urls.isEmpty()){ return new Assignment(List.of(), false); }
        String[] descs = extractImgDescs(h);
        boolean[] added = new boolean[1];
        List<Integer> seqs = new ArrayList<>();
        synchronized (lock) {
            for (int i = 0; i < urls.size(); i++) {
                seqs.add(resolveSeq(urls.get(i), i, descs, added));
            }
        }
        return new Assignment(seqs, added[0]);
    }

    /** 单张图取既有编号或新增编号（调用方持锁）。 */
    private int resolveSeq(String url, int index, String[] descs, boolean[] added) {
        int seq = -1;
        for (Map.Entry<Integer, String> e : imgIndex.entrySet()) {
            if (url.equals(e.getValue())) {
                seq = e.getKey();
                break;
            }
        }
        if (seq < 0) {
            seq = imgIndex.size() + 1;
            imgIndex.put(seq, url);
            imgDescIndex.put(seq, index < descs.length && descs[index] != null ? descs[index] : "");
            added[0] = true;
        }
        return seq;
    }

    /** 从块原文按占位出现顺序提取图片描述（第 i 个 [图片：desc] ↔ 第 i 张图；占位多于图片数时多余描述丢弃） */
    private String[] extractImgDescs(HybridRetrievalService.Hit h) {
        List<String> urls = h.images();
        String[] descs = new String[urls == null ? 0 : urls.size()];
        String content = h.content() == null ? "" : h.content();
        Matcher pm = IMG_PLACEHOLDER_PATTERN.matcher(content);
        int di = 0;
        while (pm.find() && di < descs.length) {
            String raw = pm.group();
            String d = "";
            int ci = raw.indexOf('：');
            if (ci >= 0 && raw.length() > ci + 2) {
                d = raw.substring(ci + 1, raw.length() - 1).trim();
            }
            descs[di++] = d;
        }
        return descs;
    }

    /** 一次图片并入的结果：编号清单 + 是否新增（新增才需要重发全量 image 事件）。 */
    record Assignment(List<Integer> seqs, boolean added) {}
}
