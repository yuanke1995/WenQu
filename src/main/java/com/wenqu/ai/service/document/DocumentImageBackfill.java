package com.wenqu.ai.service.document;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.parser.DocxParser;
import com.wenqu.ai.thread.ThreadPoolManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.wenqu.ai.service.agents.VisionService;

/**
 * 补齐文档中无描述图片：后台逐图调视觉模型补描述并回写知识块。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class DocumentImageBackfill {

    /** 图片占位符：docx 解析出的内嵌图标记 */
    private static final Pattern IMG_PH = Pattern.compile("\\[图片(?:：[^\\]]*)?]");

    private final AiDocumentMapper documentMapper;
    private final KnowledgeBaseMapper kbMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final VisionService visionService;
    private final DocxParser docxParser;
    private final DocumentChunkService chunkService;
    private final DocumentParseState parseState;
    private final DocumentParseParamsSupport paramsSupport;

    /** 图片描述补齐进行中标志（docId -> true；防并发重复触发） */
    private final Map<String, Boolean> descBackfillRunning = new ConcurrentHashMap<>();

    /**
     * 补齐文档中"无描述"图片（解析时视觉调用失败/超限留下的裸 [图片] 占位）：
     * 后台逐图调视觉模型补描述，成功则回写知识块（[图片]→[图片：描述]）并重新向量化 + 关键词索引同步，
     * 保证图片语义最终全部进入 RAG。仍失败的图保留裸占位（下次触发/重解析再补），全程不阻断主流程。
     */
    public void backfillImageDescriptions(String docId) {
        if (docId == null || docId.isBlank()) {
            return;
        }
        if (descBackfillRunning.putIfAbsent(docId, Boolean.TRUE) != null) {
            return;
        }
        boolean submitted = ThreadPoolManager.execute(() -> runBackfillSafely(docId));
        if (!submitted) {
            // fail-loud：任务被共享池丢弃（队列满）——必须落状态，不留无感知缺口
            descBackfillRunning.remove(docId);
            log.error("[FAIL-LOUD] [{}] 图片描述补齐任务被丢弃（后台队列满），请稍后重试", docId);
            try {
                AiDocument d = documentMapper.selectById(docId);
                String base = d == null || d.getParseDesc() == null ? "" : d.getParseDesc();
                parseState.update(docId, 100,
                        (base.isEmpty() ? "" : base + "；") + "补描述未执行（后台队列满，可稍后重试）", true);
            } catch (Exception ignored) {
            }
        }
    }

    private void runBackfillSafely(String docId) {
        try {
            runBackfill(docId);
        } catch (Exception e) {
            log.warn("[{}] 图片描述补齐任务异常: {}", docId, e.getMessage());
        } finally {
            descBackfillRunning.remove(docId);
            visionService.clearParseScope();
        }
    }

    private void runBackfill(String docId) {
        // 补描述跑在共享池线程（非解析线程）：图片描述属"描述"槽位——文档级覆盖优先，其次库级 visionRef
        String vRef = resolveVisionRef(docId);
        if (!vRef.isBlank()) {
            visionService.startParseScope(vRef);
        }
        List<Knowledge> blocks = loadBlocks(docId);
        if (blocks.isEmpty()) {
            return;
        }
        // 1. 收集全部无描述图 URL（块内裸 [图片] 占位按序对应 images 列表）
        Set<String> missing = new LinkedHashSet<>();
        for (Knowledge k : blocks) {
            collectMissingImages(k.getContent(), DocumentTextUtils.parseImages(k.getImages()), missing);
        }
        if (missing.isEmpty()) {
            return;
        }
        // 2. 逐图补描述（串行：视觉模型是本机共享资源，不与解析/问答抢占并发）
        Map<String, String> descByUrl = describeImages(missing);
        if (descByUrl.isEmpty()) {
            return;
        }
        // 3. 回写命中块（裸占位替换；复用 updateKnowledge 重新向量化 + 索引同步）
        int written = writeDescriptions(docId, blocks, descByUrl);
        log.info("[{}] 图片描述补齐完成：补 {}/{} 张，回写 {} 块", docId, descByUrl.size(), missing.size(), written);
        // fail-loud：补完仍缺的图必须留在解析状态可见（不能只记一条日志）
        reportRemaining(docId, blocks, descByUrl);
    }

    private String resolveVisionRef(String docId) {
        AiDocument d = documentMapper.selectById(docId);
        KnowledgeBase kb =
                d == null || d.getKbId() == null || d.getKbId().isBlank()
                        ? null : kbMapper.selectById(d.getKbId());
        return d != null && d.getVisionRef() != null && !d.getVisionRef().isBlank()
                ? d.getVisionRef().trim()
                : (kb == null ? "" : paramsSupport.parseVisionRef(kb));
    }

    private List<Knowledge> loadBlocks(String docId) {
        return knowledgeMapper.selectList(
                new LambdaQueryWrapper<Knowledge>().eq(Knowledge::getDocId, docId)
                        .orderByAsc(Knowledge::getChunkIndex));
    }

    private Map<String, String> describeImages(Set<String> missing) {
        Map<String, String> descByUrl = new HashMap<>();
        for (String url : missing) {
            String desc = docxParser.describeImageUrl(url);
            if (desc != null && !desc.isBlank()) {
                descByUrl.put(url, desc);
            }
        }
        return descByUrl;
    }

    private int writeDescriptions(String docId, List<Knowledge> blocks, Map<String, String> descByUrl) {
        int written = 0;
        for (Knowledge k : blocks) {
            String newContent = replaceMissingImages(k.getContent(),
                    DocumentTextUtils.parseImages(k.getImages()), descByUrl);
            if (!newContent.equals(k.getContent())) {
                try {
                    chunkService.updateKnowledge(k.getId(), k.getTitle(), newContent);
                    written++;
                } catch (Exception e) {
                    log.warn("[{}] 知识块补描述回写失败 id={}: {}", docId, k.getId(), e.getMessage());
                }
            }
        }
        return written;
    }

    private void reportRemaining(String docId, List<Knowledge> blocks, Map<String, String> descByUrl) {
        int remaining = countRemainingMissing(blocks, descByUrl);
        if (remaining <= 0) {
            return;
        }
        log.warn("[FAIL-LOUD] [{}] 图片描述补齐后仍有 {} 张无描述（视觉模型不可用？可稍后重试补描述接口）", docId, remaining);
        try {
            AiDocument d2 = documentMapper.selectById(docId);
            String base = d2 == null || d2.getParseDesc() == null ? "" : d2.getParseDesc();
            parseState.update(docId, 100,
                    (base.isEmpty() ? "" : base + "；") + "补描述后仍有 " + remaining + " 张图无描述", true);
        } catch (Exception ignored) {
        }
    }

    /** 收集块内"无描述图"URL：content 中裸 [图片]（后无冒号）按序对应 images 列表 */
    private void collectMissingImages(String content, List<String> images, Set<String> missing) {
        if (content == null || content.isBlank() || images == null || images.isEmpty()) {
            return;
        }
        Matcher m = IMG_PH.matcher(content);
        int idx = 0;
        while (m.find()) {
            String url = images.get(Math.min(idx, images.size() - 1));
            idx++;
            if ("[图片]".equals(m.group()) && url != null && !url.isBlank()) {
                missing.add(url);
            }
        }
    }

    /** 补描述后仍无描述（本次未补上）的图片数（fail-loud 统计用） */
    private int countRemainingMissing(List<Knowledge> blocks, Map<String, String> descByUrl) {
        Set<String> missing = new LinkedHashSet<>();
        for (Knowledge k : blocks) {
            collectMissingImages(k.getContent(), DocumentTextUtils.parseImages(k.getImages()), missing);
        }
        int remain = 0;
        for (String url : missing) {
            String desc = descByUrl.get(url);
            if (desc == null || desc.isBlank()) {
                remain++;
            }
        }
        return remain;
    }

    /** 替换块内已补到描述的裸占位（[图片]→[图片：描述]）；无命中返回原 content */
    private String replaceMissingImages(String content, List<String> images, Map<String, String> descByUrl) {
        if (content == null || content.isBlank() || images == null || images.isEmpty() || descByUrl.isEmpty()) {
            return content;
        }
        Matcher m = IMG_PH.matcher(content);
        StringBuilder sb = new StringBuilder();
        int idx = 0;
        boolean changed = false;
        while (m.find()) {
            String ph = m.group();
            String url = images.get(Math.min(idx, images.size() - 1));
            idx++;
            if ("[图片]".equals(ph)) {
                String desc = descByUrl.get(url);
                if (desc != null && !desc.isBlank()) {
                    // 描述含 ASCII 方括号会截断 [图片：…] 标记（IMG_PH 等正则约定标记内不含 ]），统一换全角
                    String safe = desc.replace("[", "［").replace("]", "］");
                    m.appendReplacement(sb, "[图片：" + Matcher.quoteReplacement(safe) + "]");
                    changed = true;
                    continue;
                }
            }
            m.appendReplacement(sb, ph);
        }
        m.appendTail(sb);
        return changed ? sb.toString() : content;
    }
}
