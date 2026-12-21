package com.wenqu.ai.parser;

import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.model.Chunk;
import com.wenqu.ai.service.config.ConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Excel 解析器（POI）
 * 每个 sheet 转"行列文本"，超长按行切分；sheet 名作标题
 * <ul>
 *   <li>公式单元格求值（=A1+B2 输出计算结果而非公式原文；求值失败退公式原文）</li>
 *   <li>日期/时间按展示格式输出（yyyy-MM-dd[ HH:mm:ss]），不再输出 Excel 序列号</li>
 *   <li>数值去二进制噪声（0.30000000000000004 → 0.3），大整数/科学计数转普通记法</li>
 * </ul>
 * 单元格读取与展示值格式化的细节见 {@link ExcelCellReader}。
 *
 * @author yuanke
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ExcelParser implements DocumentParser {

    private final AppProperties properties;

    /** 配置读取点：分块粒度必须走这里，知识库 parse_params 的 chunk.maxSize 覆盖经线程局部生效 */
    private final ConfigService configService;

    /** 单块最大字符数：全局设置，或所属知识库 parse_params 的覆盖（解析任务线程内） */
    private int maxChunkSize() {
        return configService.getInt("chunk.maxSize", properties.getChunk().getMaxSize());
    }

    @Override
    public boolean supports(String ext) {
        // 仅 xlsx：XSSFWorkbook 读不了旧版 .xls（声明支持会导致必然解析失败）
        return "xlsx".equalsIgnoreCase(ext);
    }

    @Override
    public java.util.Set<String> supportedExts() {
        return java.util.Set.of("xlsx");
    }

    @Override
    public List<Chunk> parse(java.nio.file.Path file, String fileName, String docId) throws Exception {
        int maxSize = maxChunkSize();
        List<Chunk> chunks = new ArrayList<>();

        try (Workbook workbook = new XSSFWorkbook(java.nio.file.Files.newInputStream(file))) {
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            for (int s = 0; s < workbook.getNumberOfSheets(); s++) {
                Sheet sheet = workbook.getSheetAt(s);
                if (sheet == null){ continue; }
                String sheetName = sheet.getSheetName();
                Map<Integer, String> headers = null;
                for (Row row : sheet) {
                    Map<Integer, String> cells = ExcelCellReader.rowCells(row, evaluator);
                    if (cells.isEmpty()){ continue; }
                    if (headers == null) {
                        headers = cells;
                        continue;
                    }
                    int rowNo = row.getRowNum() + 1;
                    StringBuilder line = new StringBuilder("第").append(rowNo).append("行：");
                    for (Map.Entry<Integer, String> e : cells.entrySet()) {
                        String name = headers.getOrDefault(e.getKey(), "列" + (e.getKey() + 1));
                        if (line.length() > 9){ line.append(" | "); }
                        line.append(name).append(": ").append(e.getValue());
                    }
                    String text = line.toString();
                    if (text.length() > maxSize){ text = text.substring(0, maxSize) + "…（已截断）"; }
                    // 坐标走 titlePath：前端引用已支持章节路径，零 schema 改动即可定位到行
                    chunks.add(new Chunk(sheetName + " 第" + rowNo + "行", text, List.of(),
                            sheetName + "/第" + rowNo + "行"));
                }
            }
        }
        log.info("[Excel] {} 解析出 {} 个行级分块", fileName, chunks.size());
        return chunks;
    }
}
