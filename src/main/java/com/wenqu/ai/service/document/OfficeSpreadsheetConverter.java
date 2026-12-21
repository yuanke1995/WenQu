package com.wenqu.ai.service.document;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.CellValue;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** xlsx 纯 POI 处理：文本 / CSV / HTML 转换与公式重算。 */
final class OfficeSpreadsheetConverter {

    private OfficeSpreadsheetConverter() {
    }

    static String toText(byte[] input) throws IOException {
        DataFormatter fmt = new DataFormatter();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(input))) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < wb.getNumberOfSheets(); i++) {
                Sheet sheet = wb.getSheetAt(i);
                sb.append("### ").append(sheet.getSheetName()).append('\n');
                for (Row row : sheet) {
                    List<String> cells = new ArrayList<>();
                    for (Cell cell : row){ cells.add(fmt.formatCellValue(cell)); }
                    sb.append(String.join("\t", cells)).append('\n');
                }
                sb.append('\n');
            }
            return sb.toString();
        }
    }

    static String toCsv(byte[] input) throws IOException {
        DataFormatter fmt = new DataFormatter();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(input))) {
            Sheet sheet = wb.getSheetAt(0);
            StringBuilder sb = new StringBuilder();
            for (Row row : sheet) {
                List<String> cells = new ArrayList<>();
                for (Cell cell : row){ cells.add(csvCell(fmt.formatCellValue(cell))); }
                while (!cells.isEmpty() && cells.get(cells.size() - 1).isEmpty()) {
                    cells.remove(cells.size() - 1);
                }
                if (cells.isEmpty()){ continue; }
                sb.append(String.join(",", cells)).append('\n');
            }
            return sb.toString();
        }
    }

    static String toHtml(byte[] input) throws IOException {
        DataFormatter fmt = new DataFormatter();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(input))) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < wb.getNumberOfSheets(); i++) {
                Sheet sheet = wb.getSheetAt(i);
                sb.append("<h3>").append(OfficeHtmlUtils.escapeHtml(sheet.getSheetName())).append("</h3>");
                sb.append("<table border=\"1\" cellspacing=\"0\" cellpadding=\"4\">");
                for (Row row : sheet) {
                    sb.append("<tr>");
                    for (Cell cell : row) {
                        sb.append("<td>").append(OfficeHtmlUtils.escapeHtml(fmt.formatCellValue(cell))).append("</td>");
                    }
                    sb.append("</tr>");
                }
                sb.append("</table>");
            }
            return OfficeHtmlUtils.page(sb.toString());
        }
    }

    private static String csvCell(String v) {
        String s = v == null ? "" : v;
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    /**
     * 重算 xlsx 全部公式并回写缓存值。返回新的 xlsx 字节与统计。
     * <p>POI 的求值器覆盖常用函数；个别函数（如部分财务/外部引用）求不出时**不吞掉**：
     * 计入 {@code failedCells} 原样返回，让模型/用户知道「这几格没算出来」，而不是显示旧值当成功。
     */
    static OfficeDocumentService.RecalcResult recalculate(byte[] input) throws IOException {
        List<String> failed = new ArrayList<>();
        int formulaCells = 0;
        int errors = 0;
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(input))) {
            FormulaEvaluator evaluator = wb.getCreationHelper().createFormulaEvaluator();
            for (int si = 0; si < wb.getNumberOfSheets(); si++) {
                Sheet sheet = wb.getSheetAt(si);
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        if (cell.getCellType() != CellType.FORMULA){ continue; }
                        formulaCells++;
                        errors += evaluateCell(sheet.getSheetName(), cell, evaluator, failed);
                    }
                }
            }
            // 让 Excel/WPS 打开时也强制重算一次（缓存值只是本次结果）
            wb.setForceFormulaRecalculation(true);
            try {
                evaluator.evaluateAll();
            } catch (RuntimeException ignore) {
                // 个别不受支持的函数已在逐格统计里计入 failedCells；evaluateAll 再抛不能把整份文件判失败
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return new OfficeDocumentService.RecalcResult(out.toByteArray(), formulaCells, errors, failed);
        }
    }

    /** 求值单个公式单元格，失败计入 failed 列表并返回错误数（0 或 1） */
    private static int evaluateCell(String sheetName, Cell cell, FormulaEvaluator evaluator, List<String> failed) {
        String ref = sheetName + "!" + cell.getAddress();
        try {
            CellValue v = evaluator.evaluate(cell);
            if (v != null && v.getCellType() == CellType.ERROR) {
                failed.add(ref + " → " + v.getErrorValue());
                return 1;
            }
            return 0;
        } catch (RuntimeException ex) {
            failed.add(ref + " → " + ex.getClass().getSimpleName()
                    + (ex.getMessage() == null ? "" : ": " + ex.getMessage()));
            return 1;
        }
    }
}
