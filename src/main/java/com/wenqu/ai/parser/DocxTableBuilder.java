package com.wenqu.ai.parser;

import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Docx 表格转 Markdown 协作者：识别修订记录表、抽取单元格网格、前向回填合并单元格、
 * 输出代码块或 Markdown 表格。
 *
 * <p>从 {@link DocxParser} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
final class DocxTableBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(DocxParser.class);

    private DocxTableBuilder() {
    }

    /** 表格网格：逐行单元格文本、vMerge 续格标记与最大列数。 */
    private record TableGrid(List<List<String>> rows, List<List<Boolean>> flags, int colCount) {}

    /**
     * 将 Word 表格解析为 Markdown：
     * - 单列表格（作者常用表格排版代码/命令/模板）→ 输出为代码块，保留原始换行
     * - 多列表格 → Markdown 表格（保留行/列结构），单元格内多段改用 &lt;br&gt; 保留换行
     * - 单元格内竖线转义（防止破坏表格语法）
     */
    static StringBuilder buildMarkdownTable(XWPFTable table) {
        // 文档修订记录表：表头是 版本/修订/审核/批准 一类元信息列，数据行是"修订人/日期"占位符，
        // 没有任何业务内容，且"审核/批准/修订"这些词会干扰检索，直接不产出
        if (isRevisionHistoryTable(table)) {
            LOG.debug("跳过文档修订记录表（无业务内容）");
            return new StringBuilder();
        }
        TableGrid tableGrid = readGrid(table);
        if (tableGrid.rows().isEmpty()){ return new StringBuilder(); }
        forwardFillMerged(tableGrid.rows(), tableGrid.flags(), tableGrid.colCount());

        // 单列表格：极可能是"代码/命令/模板容器"，输出为代码块（LLM 识别为代码、前端渲染代码样式）
        if (tableGrid.colCount() == 1) {
            return buildCodeBlock(tableGrid.rows());
        }
        return buildMarkdown(tableGrid.rows(), tableGrid.colCount());
    }

    /** 抽取整表网格：保留单元格内多段换行，并记录 vMerge 续格标记。 */
    private static TableGrid readGrid(XWPFTable table) {
        List<List<String>> grid = new ArrayList<>();
        // 垂直合并（vMerge=continue）标记：POI 把续格的文本留空，导致该行丢失所属分类。
        // 例："数字组件"下连排的"货币模式/精确小数/大小限制"，续格的组件名是空的，
        // 切块后这些行变成无归属行（向量与关键词都召不回），必须按上一行同列回填。
        List<List<Boolean>> vMergeContinue = new ArrayList<>();
        int colCount = 0;
        for (XWPFTableRow row : table.getRows()) {
            List<String> cells = new ArrayList<>();
            List<Boolean> conts = new ArrayList<>();
            for (XWPFTableCell cell : row.getTableCells()) {
                conts.add(isVMergeContinue(cell));
                cells.add(cellText(cell));
            }
            colCount = Math.max(colCount, cells.size());
            grid.add(cells);
            vMergeContinue.add(conts);
        }
        return new TableGrid(grid, vMergeContinue, colCount);
    }

    /** 单元格文本：逐段落提取并保留单元格内换行（getTextRecursively 会丢失段落分隔，导致多行命令粘连）。 */
    private static String cellText(XWPFTableCell cell) {
        StringBuilder ct = new StringBuilder();
        for (XWPFParagraph p : cell.getParagraphs()) {
            String t = p.getText().trim();
            if (!t.isEmpty()) {
                if (ct.length() > 0){ ct.append('\n'); }
                ct.append(t);
            }
            String textboxExtra = DocxTextboxExtractor.textboxExtraText(p);
            if (!textboxExtra.isEmpty()) {
                if (ct.length() > 0){ ct.append('\n'); }
                ct.append(textboxExtra);
            }
        }
        return ct.toString();
    }

    /** 单列表格输出为代码块，保留原始换行。 */
    private static StringBuilder buildCodeBlock(List<List<String>> grid) {
        StringBuilder code = new StringBuilder("```\n");
        for (List<String> row : grid) {
            for (String c : row) {
                if (c.isEmpty()){ continue; }
                code.append(c).append('\n');
            }
        }
        code.append("```");
        return code;
    }

    /** 多列表格输出为 Markdown 表格（首行后紧跟分隔行）。 */
    private static StringBuilder buildMarkdown(List<List<String>> grid, int colCount) {
        StringBuilder sb = new StringBuilder();
        // 补齐每行到统一列数（合并单元格/不规则表格），并输出
        for (int r = 0; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            while (row.size() < colCount){ row.add(""); }
            // 单元格内换行用 <br>（Markdown 表格标准写法），竖线转义防破坏语法
            List<String> escaped = escapeRow(row);
            // 先输出当前行，再在首行（表头）之后紧跟分隔行（Markdown 语法：| 表头 | → | --- | → | 数据 |）
            sb.append("| ").append(String.join(" | ", escaped)).append(" |\n");
            if (r == 0 && grid.size() > 1) {
                sb.append("| ")
                    .append(String.join(" | ", Collections.nCopies(colCount, "---"))).append(" |\n");
            }
        }
        return sb;
    }

    /** 行内单元格转义：竖线与换行。 */
    private static List<String> escapeRow(List<String> row) {
        List<String> escaped = new ArrayList<>();
        for (String c : row) {
            escaped.add(c.replace("|", "\\|").replace("\n", "<br>"));
        }
        return escaped;
    }

    /**
     * 垂直合并单元格的前向回填：让每行都带上所属分类。
     * 典型场景——"数字组件"下连排的"货币模式/精确小数/大小限制"，续格的组件名在 POI 里是空串，
     * 切块后这些行变成无归属行，向量与关键词都召不回。
     * <p>优先按 vMerge=continue 精确判定；取不到该属性（poi-ooxml-lite 未打包 schema 类）时，
     * 退回列空值率启发式（空值率 20%~80% 视为存在合并单元格的列）。
     */
    private static void forwardFillMerged(List<List<String>> grid, List<List<Boolean>> flags, int colCount) {
        boolean vMergeAvailable = hasVMergeFlags(flags);
        for (int c = 0; c < colCount; c++) {
            if (!vMergeAvailable && !looksMergedColumn(grid, c)){ continue; }
            fillColumn(grid, flags, c, vMergeAvailable);
        }
    }

    /** 是否取到了任一 vMerge 标记（取不到则走启发式）。 */
    private static boolean hasVMergeFlags(List<List<Boolean>> flags) {
        for (List<Boolean> row : flags) {
            for (Boolean b : row) {
                if (b != null) { return true; }
            }
        }
        return false;
    }

    /** 单列前向回填：续格为空时沿用上方最近的非空值。 */
    private static void fillColumn(List<List<String>> grid, List<List<Boolean>> flags, int c,
                                   boolean vMergeAvailable) {
        String carried = null;
        for (int r = 0; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            if (c >= row.size()){ continue; }
            String v = row.get(c);
            boolean isContinue = !vMergeAvailable
                    || (c < flags.get(r).size() && Boolean.TRUE.equals(flags.get(r).get(c)));
            if (isContinue && (v == null || v.isEmpty()) && carried != null) {
                row.set(c, carried);
            } else if (v != null && !v.isEmpty()) {
                carried = v;
            }
        }
    }

    /** 列空值率启发式：介于阈值之间视为含合并单元格的分类列（过低=本无合并，过高=整列空） */
    private static boolean looksMergedColumn(List<List<String>> grid, int c) {
        int total = 0;
        int empty = 0;
        for (List<String> row : grid) {
            if (c >= row.size()){ continue; }
            total++;
            String v = row.get(c);
            if (v == null || v.isEmpty()){ empty++; }
        }
        // 行数下限 + 非空值下限（首列=分类列，允许"一个值统辖全表"的形态；其余列保守，防稀疏列被误填）
        int minNonEmpty = (c == 0) ? 1 : 2;
        if (total < 4 || total - empty < minNonEmpty){ return false; }
        double ratio = (double) empty / total;
        // 首列通常是"分类/组件"列：一个值统辖很多行（实测「全局设置」辖 11 行，空值率 85%），
        // 因此上限放宽到 0.95；其余列保持保守，避免把"备注"这类稀疏列的值复制到下方各行
        double upper = (c == 0) ? 0.95 : 0.8;
        return ratio > 0.2 && ratio < upper;
    }

    /** vMerge=continue 判定；反射失败返回 null（表示不可判定，交给启发式） */
    private static Boolean isVMergeContinue(XWPFTableCell cell) {
        try {
            java.lang.reflect.Method m = XWPFTableCell.class.getMethod("getVerticalMerge");
            Object v = m.invoke(cell);
            return v == null ? Boolean.FALSE : Boolean.valueOf("CONTINUE".equals(String.valueOf(v)));
        } catch (Exception t) {
            return null;
        }
    }

    /**
     * 文档修订记录表判定：首行同时含「版本」「修订」与（「审核」或「批准」）。
     * 这类表是文档元信息（修订人/日期占位），没有业务内容，进知识库只会干扰检索。
     */
    private static boolean isRevisionHistoryTable(XWPFTable table) {
        try {
            if (table.getRows().isEmpty()){ return false; }
            StringBuilder head = new StringBuilder();
            for (XWPFTableCell c : table.getRows().get(0).getTableCells()) {
                head.append(c.getText()).append('|');
            }
            String h = head.toString();
            return h.contains("版本") && h.contains("修订") && (h.contains("审核") || h.contains("批准"));
        } catch (Exception e) {
            return false;
        }
    }
}
