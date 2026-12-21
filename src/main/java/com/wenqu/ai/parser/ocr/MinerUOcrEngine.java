package com.wenqu.ai.parser.ocr;

import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.parser.DocumentParser;
import com.wenqu.ai.service.config.ConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MinerU 版面解析引擎（parse.ocrEngine = mineru）。
 * <p>
 * HTTP 契约与问渠新栈 {@code MinerUParser} 一致（MinerU http-server / mineru-api 2.x）：
 * <ul>
 *   <li>健康检查：GET {uri}/openapi.json，200 且 paths 含 /file_parse = 可用；</li>
 *   <li>解析：POST {uri}/file_parse，multipart/form-data（files=PDF 字节 + 表单参数，
 *       response_format_zip=true），响应体为 zip，取其中的 .md 即该批 markdown。</li>
 * </ul>
 * <b>分批提交</b>：按「目标单批时长 ~4 分钟」反推批大小（pipeline 24 页/批，hybrid 8 页/批），
 * 逐批 start_page_id/end_page_id 提交、批 markdown 以批起始页号为 page 号顺序拼接。
 * 动机：民法典 188 页整份提交要 30+ 分钟，撞死 parse.ocrTimeoutMs（10 分钟）——
 * HTTP 连接挂半小时也脆，且等待期只能估算进度。分批后单请求短、批完成即真实推进、
 * 单批超时预算随批页数自适应（max(配置值, 批页数×单页经验×2)）。
 * <p>
 * S1 范围说明：return_images=false 不回传图片（接老副本 [图片N] 落盘机制后再开）。
 * 所有失败 fail-loud 抛 BizException，绝不回落文本层。
 * HTTP 交互见 {@link MinerUHttpClient}，响应解析见 {@link MinerUResponseSupport}。
 *
 * @author yuanke
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MinerUOcrEngine implements OcrEngine {

    /** 目标单批时长：批大小按此反推（CPU pipeline ≈24 页、hybrid ≈8 页），控制单请求时长与 HTTP 连接风险 */
    private static final long TARGET_BATCH_MS = 240_000L;

    private static final int MIN_BATCH_PAGES = 4;
    private static final int MAX_BATCH_PAGES = 30;

    private final ConfigService configService;

    @Override
    public String id() {
        return "mineru";
    }

    private String uri() {
        String u = configService.get("parse.ocrMineruUri");
        return (u == null || u.isBlank()) ? "" : u.replaceAll("/+$", "");
    }

    @Override
    public EngineHealth probe() {
        return MinerUHttpClient.probe(uri());
    }

    @Override
    public List<PageMarkdown> parse(Path pdf, String fileName) throws Exception {
        return parse(pdf, fileName, null);
    }

    @Override
    public List<PageMarkdown> parse(Path pdf, String fileName,
                                    DocumentParser.ParseProgress progress) throws Exception {
        String base = uri();
        // 表单参数对齐 2.7.6 mineru-api（/file_parse）；lang_list 单 part 值 "ch"（FastAPI List[str] 收单值即 ["ch"]）。
        // backend 默认 pipeline：多语言通用、无幻觉、CPU 可跑；hybrid-auto-engine 要本地跑 VLM，
        // CPU-only 容器上极慢（默认值可用 parse.ocrMineruBackend 调整）
        String backend = configService.get("parse.ocrMineruBackend") == null
                || configService.get("parse.ocrMineruBackend").isBlank()
                ? "pipeline" : configService.get("parse.ocrMineruBackend").trim();
        long perPageMs = "pipeline".equals(backend) ? EstimatedProgress.PER_PAGE_MS : EstimatedProgress.PER_PAGE_MS * 3;
        long floorTimeoutMs = configService.getInt("parse.ocrTimeoutMs", ConfigDefaults.PARSE_OCR_TIMEOUT_MS);

        int total;
        try (PDDocument d = Loader.loadPDF(pdf.toFile())) {
            total = d.getNumberOfPages();
        }
        // 目标单批时长反推批大小：pipeline 24 页、hybrid 8 页（clamp 到 [4,30]）
        int batchPages = (int) Math.max(MIN_BATCH_PAGES,
                Math.min(MAX_BATCH_PAGES, TARGET_BATCH_MS / perPageMs));
        int batchCount = (total + batchPages - 1) / batchPages;

        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("lang_list", "ch");
        fields.put("backend", backend);
        fields.put("parse_method", "auto");
        fields.put("formula_enable", "true");
        fields.put("table_enable", "true");
        fields.put("start_page_id", "0");              // 批内覆盖
        fields.put("end_page_id", "99999");
        fields.put("return_md", "true");
        fields.put("return_images", "false");          // 不回填图片，见类注释
        fields.put("response_format_zip", "true");

        byte[] body = Files.readAllBytes(pdf);
        log.info("[MinerU] {} 提交版面解析（{}，{}KB，{} 页，backend={}，分 {} 批 × ≤{} 页）",
                fileName, base, body.length / 1024, total, backend, batchCount, batchPages);

        DocumentParser.ParseProgress cb = progress != null ? progress : (p, d) -> { };
        List<PageMarkdown> out = new ArrayList<>();
        long t0 = System.currentTimeMillis();
        for (int start = 0, batchNo = 1; start < total; start += batchPages, batchNo++) {
            int endIncl = Math.min(start + batchPages, total) - 1;   // end_page_id 为闭区间
            int batchPageCount = endIncl - start + 1;
            int fromPct = 12 + start * 16 / total;                    // 已完成 start 页
            int toPct = Math.max(fromPct + 1, 12 + (endIncl + 1) * 16 / total);
            // 单批预算 = max(配置下限, 批页数 × 单页经验 × 2)——页数多的文档自适应放宽，不再撞死固定超时
            long budgetMs = Math.max(floorTimeoutMs, batchPageCount * perPageMs * 2);

            try (EstimatedProgress est = EstimatedProgress.start(new EstimatedProgress.StartSpec(cb,
                    "MinerU 第 " + batchNo + "/" + batchCount + " 批（第 " + (start + 1) + "~" + (endIncl + 1)
                            + " 页 / 共 " + total + " 页）",
                    batchPageCount, perPageMs, fromPct, toPct))) {
                fields.put("start_page_id", String.valueOf(start));
                fields.put("end_page_id", String.valueOf(endIncl));
                HttpResponse<byte[]> resp;
                try {
                    resp = MinerUHttpClient.sendParse(base + "/file_parse", fileName, body, fields,
                            Duration.ofMillis(budgetMs));
                } catch (HttpTimeoutException e) {
                    throw new com.wenqu.ai.common.BizException("「" + fileName
                        + "」第 " + (start + 1) + "~" + (endIncl + 1)
                            + " 页批次解析超时（预算 " + budgetMs / 60000 + " 分钟，CPU 经验约 " + perPageMs / 1000 + "s/页）。"
                            + "可在设置页调大 parse.ocrTimeoutMs；大文档建议改用 none 引擎或部署 GPU 版服务");
                }
                if (resp.statusCode() != 200) {
                    String detail = abbreviateDetail(resp.body());
                    throw new com.wenqu.ai.common.BizException("MinerU 第 " + (start + 1) + "~" + (endIncl + 1)
                            + " 页批次请求失败: HTTP " + resp.statusCode() + " " + detail);
                }
                String md = extractMarkdown(resp.body());
                if (md != null && !md.isBlank()) {
                    out.add(new PageMarkdown(start + 1, md.trim()));
                }
                // 空批（纯空白页）合法跳过，与整份模式对空页的处理一致
            }
        }

        if (out.isEmpty()) {
            throw new com.wenqu.ai.common.BizException("「" + fileName + "」MinerU 解析 " + total + " 页未得到任何文本内容");
        }
        long totalMs = System.currentTimeMillis() - t0;
        log.info("[MinerU] {} 完成：{} 批 / {} 页 / markdown 共 {} 字符，耗时 {}", fileName, batchCount, total,
                out.stream().mapToInt(m -> m.markdown().length()).sum(),
                totalMs < 90_000 ? totalMs / 1000 + "s" : totalMs / 60000 + " 分钟");
        return out;
    }

    /**
     * 构造 multipart/form-data 请求体（RFC 7578；boundary 随机）。
     * 包内可见供冒烟验证；字段顺序：普通表单字段在前、文件在后（与新栈 HttpUtil 同语义）。
     */
    static byte[] buildMultipartBody(String fileName, byte[] fileContent,
                                     Map<String, String> fields, String boundary) {
        return MinerUHttpClient.buildMultipartBody(fileName, fileContent, fields, boundary);
    }

    /** 从 MinerU 响应 zip 中提取第一个 .md 条目（整份 markdown）。包内可见供冒烟验证。 */
    static String extractMarkdown(byte[] zipBytes) throws IOException {
        return MinerUResponseSupport.extractMarkdown(zipBytes);
    }

    static String abbreviateDetail(byte[] body) {
        return MinerUResponseSupport.abbreviateDetail(body);
    }

    static String abbreviate(String s) {
        return MinerUResponseSupport.abbreviate(s);
    }
}
