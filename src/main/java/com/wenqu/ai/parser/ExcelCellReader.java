package com.wenqu.ai.parser;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellValue;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Excel 单元格读取与展示值格式化（从 {@link ExcelParser} 抽出）。
 * <ul>
 *   <li>公式单元格求值（求值失败退公式原文）；</li>
 *   <li>日期/时间按展示格式输出；</li>
 *   <li>数值去二进制噪声，大整数/科学计数转普通记法。</li>
 * </ul>
 */
final class ExcelCellReader {

    private static final DateTimeFormatter DATETIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private ExcelCellReader() {
    }

    /** 按物理列号保留单元格位置，空单元格不占位错列 */
    static Map<Integer, String> rowCells(Row row, FormulaEvaluator evaluator) {
        Map<Integer, String> cells = new LinkedHashMap<>();
        for (Cell cell : row) {
            String v = cellValue(cell, evaluator);
            if (!v.isEmpty()){ cells.put(cell.getColumnIndex(), v); }
        }
        return cells;
    }

    private static String cellValue(Cell cell, FormulaEvaluator evaluator) {
        if (cell == null){ return ""; }
        return switch (cell.getCellType()) {
            case STRING -> cell.getStringCellValue().trim();
            case NUMERIC -> DateUtil.isCellDateFormatted(cell)
                    ? formatDate(cell.getLocalDateTimeCellValue())
                    : formatNumber(cell.getNumericCellValue());
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            case FORMULA -> formulaValue(cell, evaluator);
            default -> "";
        };
    }

    /**
     * 公式求值：成功按结果类型格式化（日期按日期格式），求值失败（未解析/循环引用等）退公式原文，
     * 保证"能取到值就不输出公式串"——公式原文对问答无信息量。
     */
    private static String formulaValue(Cell cell, FormulaEvaluator evaluator) {
        if (evaluator == null){ return cell.getCellFormula(); }
        try {
            CellValue cv = evaluator.evaluate(cell);
            return switch (cv.getCellType()) {
                case NUMERIC -> DateUtil.isCellDateFormatted(cell)
                        ? formatDate(DateUtil.getLocalDateTime(cv.getNumberValue()))
                        : formatNumber(cv.getNumberValue());
                case STRING -> cv.getStringValue().trim();
                case BOOLEAN -> String.valueOf(cv.getBooleanValue());
                case ERROR -> "#" + FormulaError.forInt(cv.getErrorValue()).getString();
                default -> "";
            };
        } catch (Exception e) {
            return cell.getCellFormula();
        }
    }

    /** 数值去显示噪声：整数按 long；小数做 15 位有效数字舍入（消二进制误差）后去尾零；NaN/Inf 原样 */
    private static String formatNumber(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)){ return String.valueOf(d); }
        if (d == Math.floor(d) && Math.abs(d) < 1e15){ return String.valueOf((long) d); }
        BigDecimal bd = BigDecimal.valueOf(d).round(new MathContext(15));
        if (bd.signum() == 0){ return "0"; }
        return bd.stripTrailingZeros().toPlainString();
    }

    /** 日期：整天输出 yyyy-MM-dd，带时刻输出到秒（xlsx 无时区，纯展示语义） */
    private static String formatDate(LocalDateTime dt) {
        if (dt == null){ return ""; }
        return dt.toLocalTime().equals(LocalTime.MIDNIGHT)
                ? dt.toLocalDate().toString()
                : dt.format(DATETIME_FMT);
    }
}
