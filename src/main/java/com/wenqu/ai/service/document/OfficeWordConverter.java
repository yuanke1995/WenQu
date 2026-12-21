package com.wenqu.ai.service.document;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** docx 纯 POI 转换：文本表格提取与 HTML 渲染。 */
final class OfficeWordConverter {

    private OfficeWordConverter() {
    }

    static String toText(byte[] input) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(input))) {
            StringBuilder sb = new StringBuilder();
            for (XWPFParagraph p : doc.getParagraphs()) {
                String t = p.getText();
                if (t != null && !t.isBlank()){ sb.append(t).append('\n'); }
            }
            for (XWPFTable table : doc.getTables()) {
                for (XWPFTableRow row : table.getRows()) {
                    List<String> cells = new ArrayList<>();
                    for (XWPFTableCell c : row.getTableCells()){ cells.add(c.getText()); }
                    sb.append(String.join("\t", cells)).append('\n');
                }
            }
            return sb.toString();
        }
    }

    static String toHtml(byte[] input) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(input))) {
            StringBuilder sb = new StringBuilder("<article>");
            for (XWPFParagraph p : doc.getParagraphs()) {
                String t = p.getText();
                if (t == null || t.isBlank()){ continue; }
                sb.append("<p>").append(OfficeHtmlUtils.escapeHtml(t)).append("</p>");
            }
            for (XWPFTable table : doc.getTables()) {
                sb.append("<table border=\"1\" cellspacing=\"0\" cellpadding=\"4\">");
                for (XWPFTableRow row : table.getRows()) {
                    sb.append("<tr>");
                    for (XWPFTableCell c : row.getTableCells()) {
                        sb.append("<td>").append(OfficeHtmlUtils.escapeHtml(c.getText())).append("</td>");
                    }
                    sb.append("</tr>");
                }
                sb.append("</table>");
            }
            sb.append("</article>");
            return OfficeHtmlUtils.page(sb.toString());
        }
    }
}
