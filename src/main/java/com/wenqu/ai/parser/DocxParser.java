package com.wenqu.ai.parser;

import com.wenqu.ai.model.Chunk;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.xwpf.usermodel.BodyElementType;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFPicture;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Word(docx) 解析器
 * 段落/表格/标题层级分块 + 图片提取（压缩保存 + 视觉并发描述）
 * 从原 DocumentService 迁移，保持行为一致
 *
 * @author yuanke
 */
@Slf4j
@Component
public class DocxParser implements DocumentParser {

    private final DocxParseConfig parseConfig;
    /** 图片处理协作者：类型过滤/截断/压缩落盘/异步视觉描述与统计 */
    private final DocxImageHandler imageHandler;

    /** 解析结束后取统计（无则返回空统计），调用方展示完应 clearStats */
    public Map<String, Integer> statsOf(String docId) {
        return imageHandler.statsOf(docId);
    }

    /** 清理解析统计（解析结束后调用，防 docId 泄漏） */
    public void clearStats(String docId) {
        imageHandler.clearStats(docId);
    }

    public DocxParser(DocxParseConfig parseConfig, DocxImageHandler imageHandler) {
        this.parseConfig = parseConfig;
        this.imageHandler = imageHandler;
    }

    @PreDestroy
    public void shutdown() {
        imageHandler.shutdown();
    }

    @Override
    public boolean supports(String ext) {
        return "docx".equalsIgnoreCase(ext);
    }

    @Override
    public java.util.Set<String> supportedExts() {
        return java.util.Set.of("docx");
    }

    @Override
    public List<Chunk> parse(java.nio.file.Path file, String fileName, String docId) throws IOException {
        return parse(file, fileName, docId, null);
    }

    @Override
    public List<Chunk> parse(java.nio.file.Path file, String fileName, String docId,
        ParseProgress progress) throws IOException {
        List<Chunk> chunks = new ArrayList<>();
        var settings = parseConfig.load();
        int maxSize = settings.maxSize();
        int maxHeading = settings.maxHeading();
        boolean structural = settings.structural();
        int boundaryThreshold = settings.boundaryThreshold();
        ParseContext ctx = new ParseContext(docId, chunks, maxSize, maxHeading, structural, boundaryThreshold);
        // 图片识别进度：预扫描总数，每张描述完成上报（10→30 区间由调用方映射）
        ctx.imageProgress = initImageProgress(file, progress);

        try (XWPFDocument document = DocxDocumentOpener.open(file)) {
            // 样式表 → 标题层级映射（WPS/Word 数字样式 ID 的标题正确识别 + 目录样式跳过）
            ctx.styleLevels = DocxStyleReader.read(file);
            for (IBodyElement element : document.getBodyElements()) {
                if (element.getElementType() == BodyElementType.PARAGRAPH) {
                    if (!handleParagraph((XWPFParagraph) element, ctx)){ continue; }
                } else if (element.getElementType() == BodyElementType.TABLE) {
                    handleTable((XWPFTable) element, ctx);
                }
                flushIfNeeded(ctx);
            }
            flushChunk(ctx.title, ctx.content, ctx.currentImages, ctx.chunks, ctx.titlePath);
        }
        return chunks;
    }

    /** 解析循环状态：标题/正文/图片池/标题栈/配置上限与输出块。 */
    private final class ParseContext {
        final String docId;
        final List<Chunk> chunks;
        final int maxSize;
        final int maxHeading;
        final boolean structural;
        final int boundaryThreshold;
        String title = "概述";
        final StringBuilder content = new StringBuilder();
        // 标题栈（结构感知：章节路径注入用；Deque 末尾为当前章节）
        final ArrayDeque<String> titleStack = new ArrayDeque<>();
        String titlePath = "";
        // 当前分块待处理图片（描述异步并发生成，flush 时统一 join）
        final List<DocxSavedImage> currentImages = new ArrayList<>();
        // checksum -> 已保存图片（文档内去重，复用 URL 与描述）
        final Map<Long, DocxSavedImage> imageCache = new HashMap<>();
        final int[] imageCount = {0};
        DocxImageProgress imageProgress;
        Map<String, Integer> styleLevels;

        ParseContext(String docId, List<Chunk> chunks, int maxSize, int maxHeading,
                     boolean structural, int boundaryThreshold) {
            this.docId = docId;
            this.chunks = chunks;
            this.maxSize = maxSize;
            this.maxHeading = maxHeading;
            this.structural = structural;
            this.boundaryThreshold = boundaryThreshold;
        }
    }

    /** 处理段落：标题/toc 返回 false（跳过本轮超长 flush），正文返回 true。 */
    private boolean handleParagraph(XWPFParagraph p, ParseContext ctx) {
        String text = p.getText().trim();

        int level = headingLevel(p, ctx.styleLevels);
        if (level < 0){ return false; }// 目录段落（toc 样式，含页码）：跳过不进知识块// 目录段落（toc 样式，含页码）：跳过不进知识块
        // 标题层级上限可配（chunk.headingDepth，默认 4）：4 级（WPS/Word styleId=5）是"组件/条目"级标题，
        // 必须先于正文处理——否则「报表设计 > 组件 > 高级组件」下的「分页子表」「动态子表」「弹窗子表」
        // 会被当正文：① titlePath 缺组件名，向量召不回"XX 是什么"这类问题（实测概念块排第 18、被示例挤出前 8）
        // ② 同一章节的多个组件糊进一个块。5 级以上（"组件概述"/"基础配置"）默认仍按正文，避免切块过碎。
        if (level > 0 && level <= ctx.maxHeading) {
            applyHeading(text, level, ctx);
            return false;
        }
        appendParagraphText(p, text, ctx);
        appendParagraphPictures(p, ctx);
        return true;
    }

    /** 遇标题 flush 当前块（结构模式：按层级维护标题栈生成章节路径） */
    private void applyHeading(String text, int level, ParseContext ctx) {
        flushChunk(ctx.title, ctx.content, ctx.currentImages, ctx.chunks, ctx.titlePath);
        if (ctx.structural) {
            while (!ctx.titleStack.isEmpty() && ctx.titleStack.size() >= level){ ctx.titleStack.pollLast(); }
            ctx.titleStack.addLast(text);
            ctx.title = text;
            ctx.titlePath = ctx.titleStack.size() >= 2 ? String.join(" > ", ctx.titleStack) : "";
        } else {
            ctx.title = text;
        }
    }

    /** 正文文本（主 run 文本 + 文本框旁注；文本框内容 WPS/Word 常见，POI getText 读不到） */
    private void appendParagraphText(XWPFParagraph p, String text, ParseContext ctx) {
        if (!text.isEmpty()) {
            if (ctx.content.length() > 0){ ctx.content.append("\n"); }
            ctx.content.append(text);
        }
        String textboxExtra = DocxTextboxExtractor.textboxExtraText(p);
        if (!textboxExtra.isEmpty()) {
            if (ctx.content.length() > 0 && ctx.content.charAt(ctx.content.length() - 1) != '\n') {
                ctx.content.append("\n");
            }
            ctx.content.append(textboxExtra);
        }
    }

    /** 段落内嵌图片（图片独立成段时 text 为空，也要进块）；占位符 [图片] 立即写入原文位置。 */
    private void appendParagraphPictures(XWPFParagraph p, ParseContext ctx) {
        // 段落内嵌图片（图片独立成段时 text 为空，也要进块）
        // 占位符 [图片] 立即写入原文位置，flush 时按序替换为 [图片：描述]
        for (XWPFRun run : p.getRuns()) {
            for (XWPFPicture pic : run.getEmbeddedPictures()) {
                imageHandler.handlePicture(pic.getPictureData(), ctx.docId, ctx.currentImages,
                        ctx.imageCache, ctx.imageCount, ctx.imageProgress);
                if (ctx.content.length() > 0 && ctx.content.charAt(ctx.content.length() - 1) != '\n') {
                    ctx.content.append("\n");
                }
                ctx.content.append("[图片]");
            }
        }
    }

    /** 表格：解析为 Markdown 表格（结构模式独立成块并按行拆，非结构模式并入正文）。 */
    private void handleTable(XWPFTable table, ParseContext ctx) {
        // 表格：解析为 Markdown 表格（保留行/列结构，LLM 可理解、前端可渲染）
        StringBuilder tableText = DocxTableBuilder.buildMarkdownTable(table);
        if (tableText.length() == 0) { return; }
        if (ctx.structural) {
            handleStructuralTable(tableText.toString(), ctx);
        } else {
            if (ctx.content.length() > 0){ ctx.content.append("\n"); }
            ctx.content.append(tableText);
        }
    }

    /** 结构模式表格入块：引导句并入表格块或先 flush；超长按行拆保持语法有效。 */
    private void handleStructuralTable(String tableText, ParseContext ctx) {
        // 表格独立成块（不与其他段落混杂，保持结构语义）；超长表格按行拆（重复表头/重开围栏，保持语法有效）
        // 但表格的引导句（"（一）下表为各个组件功能表单："）必须并入表格块：
        // 实测这些引导句独立成块只有 15 字、检索价值为零，而表格块又恰好缺这层上下文
        String lead = ctx.content.toString().trim();
        boolean inlineLead = !lead.isEmpty() && lead.length() <= 120
                && !lead.contains("[图片") && ctx.currentImages.isEmpty();
        if (inlineLead) {
            ctx.content.setLength(0); // 并入表格，不再单独成块
        } else {
            flushChunk(ctx.title, ctx.content, ctx.currentImages, ctx.chunks, ctx.titlePath);
            lead = "";
        }
        String tableBody = lead.isEmpty() ? tableText : lead + "\n" + tableText;
        addTableChunks(ctx.title, tableBody, ctx.titlePath, ctx.chunks, ctx.maxSize);
    }

    /** 超长 flush（图片描述按平均 40 字估算计入长度）。 */
    private void flushIfNeeded(ParseContext ctx) {
        // 超长 flush（图片描述按平均 40 字估算计入长度）
        int estimated = ctx.content.length() + ctx.currentImages.size() * 40;
        if (ctx.structural) {
            // 结构模式：≥maxSize 硬切（按段落/句边界拆多块，单块 ≤maxSize）；[阈值,maxSize) 在段落边界断块
            if (estimated >= ctx.maxSize) {
                flushStructural(ctx.title, ctx.content, ctx.currentImages, ctx.chunks, ctx.titlePath, ctx.maxSize);
            } else if (estimated >= ctx.boundaryThreshold) {
                flushChunk(ctx.title, ctx.content, ctx.currentImages, ctx.chunks, ctx.titlePath);
            }
        } else if (estimated > ctx.maxSize) {
            flushChunk(ctx.title, ctx.content, ctx.currentImages, ctx.chunks, ctx.titlePath);
        }
    }

    /** 预扫描图片总数并构造图片识别进度上报器（预扫描失败只告警，不影响解析）。 */
    private DocxImageProgress initImageProgress(Path file, ParseProgress progress) {
        if (progress == null) { return null; }
        int total = 0;
        try (XWPFDocument scan = DocxDocumentOpener.open(file)) {
            total = DocxImageScanner.countImages(scan, imageHandler);
        } catch (Exception e) {
            log.warn("图片预扫描失败，跳过图片进度上报: {}", e.getMessage());
        }
        return new DocxImageProgress(total, progress);
    }

    /**
     * 按图片 URL 补齐描述（解析后补描述回写知识块用）：
     * URL → 落盘原图 → 压缩（与解析时同规则）→ 视觉模型描述。
     * 图片缺失/压缩失败/视觉失败返回空串（调用方保留裸占位，下次再补）。
     */
    public String describeImageUrl(String url) {
        return imageHandler.describeImageUrl(url);
    }

    /**
     * flush 当前分块：join 并发描述结果，并将 content 中 [图片] 占位按序替换为 [图片：描述]
     * （占位在解析时写入原文位置，因此图文天然交错）
     */
    private void flushChunk(String title, StringBuilder content, List<DocxSavedImage> currentImages,
            List<Chunk> chunks, String titlePath) {
        if (content.length() == 0 && currentImages.isEmpty()){ return; }
        // 极短且无图片的残片（如"下图为"这类图片引导词被 flush 单独切出来）会变成 3 字垃圾块：
        // 并入上一个块，既消除垃圾块又不丢内容；文档首块无前块可并时照常成块
        if (content.length() < 8 && currentImages.isEmpty()) {
            if (chunks.isEmpty()) {
                chunks.add(buildChunk(title, content.toString(), List.of(), titlePath));
            } else {
                Chunk last = chunks.get(chunks.size() - 1);
                chunks.set(chunks.size() - 1, new Chunk(last.title(),
                        last.content() + "\n" + content, last.images(), last.titlePath()));
            }
            content.setLength(0);
            return;
        }
        chunks.add(buildChunk(title, imageHandler.resolveImagePlaceholders(content.toString(), currentImages),
                imageUrls(currentImages), titlePath));
        content.setLength(0);
        currentImages.clear();
    }

    /**
     * 结构模式超长块硬切：内容 ≤maxSize 单块；超长按段落/句边界拆成多块（单块 ≤maxSize，预留路径前缀工作区），
     * 图片 URL 按各段 [图片] 占位出现顺序切片对应
     */
    private void flushStructural(String title, StringBuilder content,
                                 List<DocxSavedImage> currentImages, List<Chunk> chunks,
                                 String titlePath, int maxSize) {
        if (content.length() == 0 && currentImages.isEmpty()){ return; }
        String resolved = imageHandler.resolveImagePlaceholders(content.toString(), currentImages);
        if (resolved.length() <= maxSize) {
            chunks.add(new Chunk(title, resolved, imageUrls(currentImages), titlePath));
        } else {
            // 路径不入正文，切分预算无需再为前缀留空间
            int splitMax = Math.max(200, maxSize);
            List<String> urls = imageUrls(currentImages);
            int imgIdx = 0;
            for (String seg : DocxChunkSplitter.splitByBoundaries(resolved, splitMax)) {
                List<String> segUrls = new ArrayList<>();
                for (int i = 0; i < countOccurrences(seg, "[图片") && imgIdx < urls.size(); i++) {
                    segUrls.add(urls.get(imgIdx++));
                }
                chunks.add(new Chunk(title, seg, segUrls, titlePath));
            }
        }
        content.setLength(0);
        currentImages.clear();
    }

    /** 结构模式表格入块：≤maxSize 单块；超长按行拆（代码块表格重开/闭合围栏，Markdown 表格重复表头） */
    private void addTableChunks(String title, String tableText, String titlePath, List<Chunk> chunks, int maxSize) {
        if (tableText.length() <= maxSize) {
            chunks.add(new Chunk(title, tableText, List.of(), titlePath));
            return;
        }
        for (String seg : DocxChunkSplitter.splitTableRows(tableText, maxSize)) {
            chunks.add(new Chunk(title, seg, List.of(), titlePath));
        }
    }

    /** 包内可见：PdfParser 版面分块复用同一套边界语义（段落→句→字符） */
    static List<String> splitByBoundaries(String text, int max) {
        return DocxChunkSplitter.splitByBoundaries(text, max);
    }

    /** 包内可见：PdfParser 版面分块复用（Markdown 表格每段重复表头+分隔行） */
    static List<String> splitTableRows(String tableText, int max) {
        return DocxChunkSplitter.splitTableRows(tableText, max);
    }

    /**
     * 描述文本写入 [图片：…] 标记前的方括号清理：下游多处按"标记内不含 ]"正则解析
     * （CitationConvention.IMG_NUMBER_PATTERN、DocumentService IMG_PH/重叠尾巴、
     * QaLogService、历史剥离与前端 markdown 渲染），描述含 ASCII [] 会让标记被截断错配，统一换全角。
     */
    static String sanitizeDesc(String desc) {
        return DocxImageHandler.sanitizeDesc(desc);
    }

    /** 组装分块：净正文 + 图片 URL 列表 + 章节路径（路径不拼进正文，向量化/检索时再拼装） */
    private Chunk buildChunk(String title, String text, List<String> images, String titlePath) {
        return new Chunk(title, text, images, titlePath);
    }

    private List<String> imageUrls(List<DocxSavedImage> currentImages) {
        return currentImages.stream().map(DocxSavedImage::url).toList();
    }

    private int countOccurrences(String text, String sub) {
        if (text == null || sub.isEmpty()){ return 0; }
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(sub, idx)) >= 0) {
            count++;
            idx += sub.length();
        }
        return count;
    }

    /**
     * 检测段落标题层级：优先查样式映射（styleId → level，覆盖 WPS/Word 数字样式 ID）；
     * 映射未命中回退：样式名关键词 + 段落内联大纲级别。返回 -1 表示目录段落（调用方跳过）。
     */
    private int headingLevel(XWPFParagraph p, Map<String, Integer> styleLevels) {
        String style = p.getStyle();
        if (style != null && styleLevels.containsKey(style)) {
            return styleLevels.get(style);
        }
        if (style != null) {
            String s = style.toLowerCase();
            if (s.contains("heading1") || s.contains("标题1")){ return 1; }
            if (s.contains("heading2") || s.contains("标题2")){ return 2; }
            if (s.contains("heading3") || s.contains("标题3")){ return 3; }
        }
        try {
            var pPr = p.getCTP().getPPr();
            if (pPr != null && pPr.isSetOutlineLvl()) {
                int outlineLvl = pPr.getOutlineLvl().getVal().intValue();
                if (outlineLvl >= 0 && outlineLvl <= 2) {
                    return outlineLvl + 1;
                }
            }
        } catch (Exception ignored) {
        }
        return 0;
    }
}
