package com.wenqu.ai.parser;

import java.util.ArrayList;
import java.util.List;

/**
 * 超长文本/表格的边界切分协作者：段落→句→字符硬切、表格按行拆且保持 Markdown/代码块语法有效。
 *
 * <p>从 {@link DocxParser} 拆出，收敛单类耦合与单方法复杂度；
 * 包内可见，供 PdfParser 版面分块复用同一套边界语义。
 *
 * @author yuanke
 */
final class DocxChunkSplitter {

    private DocxChunkSplitter() {
    }

    /**
     * 超长文本按边界硬切：段落（\n）为单元贪心打包；超长段落按句（。！？；）拆；
     * 单句仍超长按字符硬切（兜底）
     */
    static List<String> splitByBoundaries(String text, int max) {
        List<String> result = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String para : text.split("\n", -1)) {
            if (para.isEmpty()){ continue; }
            List<String> pieces = para.length() <= max ? List.of(para) : splitLongPara(para, max);
            for (String piece : pieces) {
                if (cur.length() > 0 && cur.length() + piece.length() > max) {
                    result.add(cur.toString());
                    cur.setLength(0);
                }
                if (cur.length() > 0){ cur.append("\n"); }
                cur.append(piece);
            }
        }
        if (cur.length() > 0){ result.add(cur.toString()); }
        return result;
    }

    /** 超长段落按句拆（保留标点），单句仍超长按字符硬切 */
    private static List<String> splitLongPara(String para, int max) {
        List<String> pieces = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String s : splitSentences(para)) {
            if (s.length() > max) {
                if (cur.length() > 0) {
                    pieces.add(cur.toString());
                    cur.setLength(0);
                }
                for (int i = 0; i < s.length(); i += max) {
                    pieces.add(s.substring(i, Math.min(s.length(), i + max)));
                }
                continue;
            }
            if (cur.length() > 0 && cur.length() + s.length() > max) {
                pieces.add(cur.toString());
                cur.setLength(0);
            }
            cur.append(s);
        }
        if (cur.length() > 0){ pieces.add(cur.toString()); }
        return pieces;
    }

    /** 按句末标点拆句（保留标点）；[图片...] 标记内的标点不拆；无标点返回整段 */
    private static List<String> splitSentences(String para) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inMarker = false;
        for (int i = 0; i < para.length(); i++) {
            char c = para.charAt(i);
            cur.append(c);
            if (c == '[' && !inMarker){ inMarker = true; }
            else if (c == ']' && inMarker){ inMarker = false; }
            if (!inMarker && (c == '。' || c == '！' || c == '？' || c == '；' || c == '!' || c == '?' || c == ';')) {
                out.add(cur.toString());
                cur.setLength(0);
            }
        }
        if (cur.length() > 0){ out.add(cur.toString()); }
        return out.isEmpty() ? List.of(para) : out;
    }

    /** 超长表格按行拆：代码块表格（``` 包裹）重开/闭合围栏；Markdown 表格每段重复表头+分隔行 */
    static List<String> splitTableRows(String tableText, int max) {
        String[] lines = tableText.split("\n", -1);
        if (tableText.startsWith("```")) {
            return splitCodeTableRows(lines, max);
        }
        return splitMarkdownTableRows(tableText, lines, max);
    }

    /** 代码块表格按行拆：每段重开/闭合 ``` 围栏。 */
    private static List<String> splitCodeTableRows(String[] lines, int max) {
        List<String> rows = new ArrayList<>();
        for (int i = 1; i < lines.length - 1; i++){ rows.add(lines[i]); }
        List<String> result = new ArrayList<>();
        StringBuilder cur = new StringBuilder("```\n");
        for (String r : rows) {
            if (cur.length() > 4 && cur.length() + r.length() + 4 > max) {
                cur.append("```");
                result.add(cur.toString());
                cur = new StringBuilder("```\n");
            }
            if (cur.length() > 4){ cur.append("\n"); }
            cur.append(r);
        }
        if (cur.length() > 4) {
            cur.append("```");
            result.add(cur.toString());
        }
        return result;
    }

    /** Markdown 表格按行拆：每段前缀 = 引导句(如有) + 表头行 + 分隔行（保持每段都是合法表格）。 */
    private static List<String> splitMarkdownTableRows(String tableText, String[] lines, int max) {
        // Markdown 表格：每段前缀 = 引导句(如有) + 表头行 + 分隔行（保持每段都是合法表格）。
        // 坑：tableText 开头可能并入了引导句（"下表为xxx："），不能假定 lines[0]=表头、lines[1]=分隔行——
        // 旧写法前缀错位成"引导句+表头"，分隔行被当表体留在第一段，第二段起全部缺分隔行（孤儿表格）。
        if (lines.length < 2){ return List.of(tableText); }
        int headerIdx = findHeaderIndex(lines);
        // 防御：找不到表头行，或表头下一行不是分隔行（正常不会发生——buildMarkdownTable 保证输出分隔行），原样返回不拆
        if (headerIdx < 0 || headerIdx + 1 >= lines.length
                || !(lines[headerIdx + 1].trim().startsWith("|") && lines[headerIdx + 1].contains("-"))) {
            return List.of(tableText);
        }
        String header = headerPrefix(lines, headerIdx);
        return splitTableBody(lines, headerIdx + 2, header, max);
    }

    /** 表头行下标（只在前 3 行找首个以 | 开头的行），找不到返回 -1。 */
    private static int findHeaderIndex(String[] lines) {
        for (int i = 0; i < Math.min(3, lines.length); i++) {
            if (lines[i].trim().startsWith("|")) { return i; }
        }
        return -1;
    }

    /** 引导句（如有）+ 表头行 + 分隔行作为每段固定前缀。 */
    private static String headerPrefix(String[] lines, int headerIdx) {
        StringBuilder prefix = new StringBuilder();
        for (int i = 0; i <= headerIdx + 1; i++){ prefix.append(lines[i]).append('\n'); }// 引导句+表头+分隔行// 引导句+表头+分隔行
        return prefix.toString();
    }

    /** 表体按上限切段，每段重贴 header 前缀。 */
    private static List<String> splitTableBody(String[] lines, int start, String header, int max) {
        List<String> result = new ArrayList<>();
        StringBuilder cur = new StringBuilder(header);
        for (int i = start; i < lines.length; i++) {
            String r = lines[i];
            if (r.isBlank()){ continue; }
            if (cur.length() > header.length() && cur.length() + r.length() + 1 > max) {
                result.add(cur.toString());
                cur = new StringBuilder(header);
            }
            cur.append(r).append("\n");
        }
        if (cur.length() > header.length()){ result.add(cur.toString()); }
        return result;
    }
}
