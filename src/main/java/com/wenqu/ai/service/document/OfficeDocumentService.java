package com.wenqu.ai.service.document;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Office 文档处理内核：格式转换、公式重算、渲染预览。
 *
 * <p>所有方法都是「字节进、字节出」，不碰文件系统——文件读写、归属与交付由
 * {@link OfficeTools} 通过当前会话的工作区/沙盒文件系统完成。这样内核可在单测里
 * 用 POI 现造的文档直接验证，不依赖执行器或外部服务。
 *
 * <p>能力边界（如实标注，不假装无所不能）：
 * <ul>
 *   <li><b>纯 POI 路径</b>：docx/xlsx/pptx → txt / csv / html；xlsx 公式重算。无需外部依赖。</li>
 *   <li><b>需要 LibreOffice</b>：任意 Office 格式 → pdf，以及 docx/xlsx/pptx → png（先转 pdf 再按页栅格化）。
 *       找不到 {@code soffice} 时 fail-loud，提示安装 LibreOffice 或用 {@code WENQU_SOFFICE} 指定，
 *       绝不静默降级成「看起来成功但文件是空的」。</li>
 *   <li><b>PDF → txt / png</b>：PDFBox 直接处理，不依赖 LibreOffice。</li>
 * </ul>
 *
 * @author yuanke
 */
@Service
public class OfficeDocumentService {

    /** 单次处理的输入上限：再大就不是「在对话里看一份文档」，会拖垮堆与响应时间。 */
    public static final long MAX_INPUT_BYTES = 30L * 1024 * 1024;
    /** 渲染 PNG 的页数上限（防一次把一份 300 页 PPT 全栅格化）。 */
    public static final int MAX_RENDER_PAGES = 20;

    /** 可由纯 POI/PDFBox 直接转换出的目标格式。 */
    public static final List<String> PURE_TARGETS = List.of("txt", "csv", "html");

    public record RecalcResult(byte[] bytes, int formulaCells, int errors, List<String> failedCells) {
    }

    public record RenderResult(List<byte[]> pages, String format) {
    }

    /** 扩展名（小写、不含点）；识别不出返回空串。 */
    public static String extOf(String filename) {
        if (filename == null){ return ""; }
        int slash = Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\'));
        int dot = filename.lastIndexOf('.');
        return dot <= slash ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** 是否是可处理的 Office/PDF/文本格式。 */
    public static boolean supported(String ext) {
        return switch (ext) {
            case "docx", "xlsx", "pptx", "pdf", "txt", "md", "csv", "html", "htm" -> true;
            default -> false;
        };
    }

    // ==================== 转换 ====================

    /**
     * 把一份文档转成目标格式。
     *
     * @param targetFormat txt / csv / html / pdf（pdf 需要 LibreOffice，pdf 输入转 pdf 直接返回）
     */
    public byte[] convert(byte[] input, String srcExt, String targetFormat) throws IOException {
        requireInput(input);
        String target = targetFormat == null ? "" : targetFormat.trim().toLowerCase(Locale.ROOT);
        String src = srcExt == null ? "" : srcExt.toLowerCase(Locale.ROOT);
        if (!supported(src)){ throw new IllegalArgumentException("不支持的源格式：" + src); }
        if (target.isEmpty()){ throw new IllegalArgumentException("缺少目标格式（txt/csv/html/pdf）"); }
        if (target.equals(src)){ return input; }

        if ("pdf".equals(target)) {
            if ("pdf".equals(src)){ return input; }
            return toPdf(input, src);
        }
        if ("png".equals(target)) {
            throw new IllegalArgumentException("png 请用 officeRender（可指定页码与清晰度）");
        }
        return convertBySource(input, src, target);
    }

    private byte[] convertBySource(byte[] input, String src, String target) throws IOException {
        return switch (src) {
            case "docx" -> convertDocx(input, target);
            case "xlsx" -> convertXlsx(input, target);
            case "pptx" -> convertPptx(input, target);
            case "pdf" -> convertPdf(input, target);
            case "txt", "md", "csv", "html", "htm" -> convertText(input, target);
            default -> throw new IllegalArgumentException("不支持的转换：" + src + " → " + target);
        };
    }

    private byte[] convertDocx(byte[] input, String target) throws IOException {
        return switch (target) {
            case "txt" -> docxToText(input).getBytes(StandardCharsets.UTF_8);
            case "html" -> docxToHtml(input).getBytes(StandardCharsets.UTF_8);
            default -> throw new IllegalArgumentException("docx 不能直接转 " + target + "（可用 txt/html/pdf）");
        };
    }

    private byte[] convertXlsx(byte[] input, String target) throws IOException {
        return switch (target) {
            case "txt" -> xlsxToText(input).getBytes(StandardCharsets.UTF_8);
            case "csv" -> xlsxToCsv(input).getBytes(StandardCharsets.UTF_8);
            case "html" -> xlsxToHtml(input).getBytes(StandardCharsets.UTF_8);
            default -> throw new IllegalArgumentException("xlsx 不能直接转 " + target + "（可用 txt/csv/html/pdf）");
        };
    }

    private byte[] convertPptx(byte[] input, String target) throws IOException {
        return switch (target) {
            case "txt" -> pptxToText(input).getBytes(StandardCharsets.UTF_8);
            case "html" -> pptxToHtml(input).getBytes(StandardCharsets.UTF_8);
            default -> throw new IllegalArgumentException("pptx 不能直接转 " + target + "（可用 txt/html/pdf）");
        };
    }

    private byte[] convertPdf(byte[] input, String target) throws IOException {
        return switch (target) {
            case "txt" -> pdfToText(input).getBytes(StandardCharsets.UTF_8);
            default -> throw new IllegalArgumentException("pdf 不能直接转 " + target + "（可用 txt/png）");
        };
    }

    private byte[] convertText(byte[] input, String target) {
        String text = new String(input, StandardCharsets.UTF_8);
        return "html".equals(target) || "htm".equals(target)
                ? textToHtml(text).getBytes(StandardCharsets.UTF_8)
                : text.getBytes(StandardCharsets.UTF_8);
    }

    private static void requireInput(byte[] input) {
        if (input == null || input.length == 0){ throw new IllegalArgumentException("文件内容为空"); }
        if (input.length > MAX_INPUT_BYTES) {
            throw new IllegalArgumentException("文件过大（" + (input.length / 1024 / 1024) + "MB），上限 "
                    + (MAX_INPUT_BYTES / 1024 / 1024) + "MB");
        }
    }

    // -------- docx --------

    String docxToText(byte[] input) throws IOException {
        return OfficeWordConverter.toText(input);
    }

    String docxToHtml(byte[] input) throws IOException {
        return OfficeWordConverter.toHtml(input);
    }

    // -------- xlsx --------

    String xlsxToText(byte[] input) throws IOException {
        return OfficeSpreadsheetConverter.toText(input);
    }

    String xlsxToCsv(byte[] input) throws IOException {
        return OfficeSpreadsheetConverter.toCsv(input);
    }

    String xlsxToHtml(byte[] input) throws IOException {
        return OfficeSpreadsheetConverter.toHtml(input);
    }

    // -------- pptx --------

    String pptxToText(byte[] input) throws IOException {
        return OfficeSlidesConverter.toText(input);
    }

    String pptxToHtml(byte[] input) throws IOException {
        return OfficeSlidesConverter.toHtml(input);
    }

    // -------- pdf --------

    String pdfToText(byte[] input) throws IOException {
        return OfficePdfSupport.toText(input);
    }

    // ==================== 公式重算 ====================

    /**
     * 重算 xlsx 全部公式并回写缓存值。返回新的 xlsx 字节与统计。
     * <p>POI 的求值器覆盖常用函数；个别函数（如部分财务/外部引用）求不出时**不吞掉**：
     * 计入 {@code failedCells} 原样返回，让模型/用户知道「这几格没算出来」，而不是显示旧值当成功。
     */
    public RecalcResult recalculateXlsx(byte[] input) throws IOException {
        requireInput(input);
        return OfficeSpreadsheetConverter.recalculate(input);
    }

    // ==================== 渲染 ====================

    /**
     * 渲染成 PDF 或 PNG（每页一张）。
     *
     * @param format pdf / png
     * @param pages  要渲染的页码（1-based）；null/空 = 第 1 页（pdf 输出时为全部）
     * @param dpi    PNG 清晰度，默认 144，限制 72~300
     */
    public RenderResult render(byte[] input, String srcExt, String format, List<Integer> pages, Integer dpi)
            throws IOException {
        requireInput(input);
        String fmt = format == null ? "png" : format.trim().toLowerCase(Locale.ROOT);
        String src = srcExt == null ? "" : srcExt.toLowerCase(Locale.ROOT);
        byte[] pdf = toPdfSource(input, src);
        if ("pdf".equals(fmt)) {
            return new RenderResult(List.of(pdf), "pdf");
        }
        if (!"png".equals(fmt)){ throw new IllegalArgumentException("渲染格式只支持 pdf / png"); }
        return new RenderResult(OfficePdfSupport.renderPng(pdf, pages, dpi, MAX_RENDER_PAGES), "png");
    }

    private byte[] toPdfSource(byte[] input, String src) throws IOException {
        if ("pdf".equals(src)){ return input; }
        if ("txt".equals(src) || "md".equals(src) || "csv".equals(src) || "html".equals(src) || "htm"
            .equals(src)) {
            throw new IllegalArgumentException("文本类文件没有版面可渲染（可直接读取内容）");
        }
        return toPdf(input, src);
    }

    // ==================== LibreOffice ====================

    /** 任意受支持格式 → pdf，依赖 LibreOffice（soffice）。 */
    private byte[] toPdf(byte[] input, String srcExt) throws IOException {
        return OfficePdfSupport.toPdf(input, srcExt);
    }

    /**
     * 找到 soffice：部署级 {@code WENQU_SOFFICE}（或 JVM 属性 {@code office.sofficePath}）优先，
     * 其次常见安装位置与 PATH。刻意不放进系统设置页——这是「这台服务器上装在哪」的部署事实，
     * 不是每次对话要调的行为参数，多一个设置项就多一处要维护的面。
     */
    public String findSoffice() {
        return OfficePdfSupport.findSoffice();
    }

    // ==================== 小工具 ====================

    private static String textToHtml(String text) {
        return OfficeHtmlUtils.textToHtml(text);
    }

    static String escapeHtml(String s) {
        return OfficeHtmlUtils.escapeHtml(s);
    }

    /** 供工具层复用的转换摘要（不改变行为）。 */
    public static Map<String, Object> describe(RenderResult r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("format", r.format());
        m.put("pages", r.pages().size());
        m.put("bytes", r.pages().stream().mapToInt(b -> b.length).sum());
        return m;
    }
}
