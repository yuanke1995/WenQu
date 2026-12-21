package com.wenqu.ai.parser;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Docx 样式表解析协作者：从 word/styles.xml 建立 styleId → 标题层级（1~9）映射，
 * 目录样式（toc/目录）→ -1。
 *
 * <p>从 {@link DocxParser} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
final class DocxStyleReader {

    private static final Logger LOG = LoggerFactory.getLogger(DocxParser.class);

    /** 标题样式名匹配（"heading 1" / "标题 1" / "Heading1"） */
    private static final Pattern HEADING_STYLE_NAME = Pattern.compile("(?i)(?:heading|标题)\\s*(\\d+)");

    private DocxStyleReader() {
    }

    /**
     * 解析文档样式表：styleId → 标题层级（1~9），目录样式（toc/目录）→ -1。
     * WPS/Word 生成的中文文档常把内置标题样式 ID 定义成数字（2=标题1、3=标题2、4=标题3...），
     * 直接按 ID 数字匹配（s.equals("2")）会整体错位/漏识别——必须按样式 name 或样式级 outlineLvl 建立映射。
     * 直接从 docx zip 读 word/styles.xml（POI XWPFStyles 无遍历 API，且各版本不一致）。
     */
    static Map<String, Integer> read(Path docxFile) {
        Map<String, Integer> map = new HashMap<>();
        try {
            byte[] xml = readStylesXml(docxFile);
            if (xml == null){ return map; }
            Document d = parseXml(xml);
            NodeList styleNodes = d.getElementsByTagName("w:style");
            for (int i = 0; i < styleNodes.getLength(); i++) {
                applyStyle((Element) styleNodes.item(i), map);
            }
        } catch (Exception e) {
            // fail-loud：样式映射失败 → 标题识别退化，块会全用默认标题——必须 warn 可见（此前 debug 级静默吞掉难排查）
            LOG.warn("[FAIL-LOUD] 样式层级映射解析失败，标题识别将退化（块标题可能全部相同）: {}", e.getMessage());
        }
        return map;
    }

    /** 从 docx zip 中读出 word/styles.xml 字节；不存在返回 null。 */
    private static byte[] readStylesXml(Path docxFile) throws IOException {
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(docxFile))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if ("word/styles.xml".equals(entry.getName())) {
                    return zis.readAllBytes();
                }
            }
        }
        return null;
    }

    /** 禁用 DOCTYPE 与外部实体后解析 styles.xml（防 XXE）。 */
    private static Document parseXml(byte[] xml) throws Exception {
        // 防 XXE：styles.xml 来自上传文件，禁用 DOCTYPE 与外部实体（恶意 docx 可借实体读取/探测内网）
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        try {
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
            dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        } catch (ParserConfigurationException ignored) {
            // 上述特性不可用时由下方兜底开关再拦一层（老 JDK/自定义实现）
            dbf.setXIncludeAware(false);
            dbf.setExpandEntityReferences(false);
        }
        dbf.setXIncludeAware(false);
        dbf.setExpandEntityReferences(false);
        return dbf.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
    }

    /** 单条 w:style → 标题层级映射（仅段落样式）。 */
    private static void applyStyle(Element se, Map<String, Integer> map) {
        if (!"paragraph".equals(se.getAttribute("w:type"))){ return; }
        String id = se.getAttribute("w:styleId");
        if (id == null || id.isEmpty()){ return; }
        String name = childText(se, "w:name");
        if (name != null && !name.isBlank()) {
            String nm = name.trim();
            // 目录样式段落（含页码）→ 跳过，不混入知识块
            if (nm.toLowerCase().startsWith("toc") || nm.startsWith("目录")) {
                map.put(id, -1);
                return;
            }
            Matcher m = HEADING_STYLE_NAME.matcher(nm);
            if (m.matches()) {
                map.put(id, Integer.parseInt(m.group(1)));
                return;
            }
        }
        // 样式级 outlineLvl（WPS/Word 标题样式在样式定义里带大纲级别，段落内联通常没有）
        applyOutlineLevel(se, id, map);
    }

    /** 样式级 outlineLvl（0~8 → 标题层级 1~9）。 */
    private static void applyOutlineLevel(Element se, String id, Map<String, Integer> map) {
        String lvlStr = childText(se, "w:pPr", "w:outlineLvl", "w:val");
        if (lvlStr != null) {
            try {
                int lvl = Integer.parseInt(lvlStr.trim());
                if (lvl >= 0 && lvl <= 8){ map.put(id, lvl + 1); }
            } catch (NumberFormatException ignored) {
            }
        }
    }

    /**
     * 取直接子元素值（逐级 path 查找：w:name 或 w:pPr/w:outlineLvl/w:val）。
     * OOXML 的值通常承载在 w:val 属性而非元素文本（如 &lt;w:name w:val="heading 1"/&gt;），
     * 文本为空时回退读 w:val 属性——否则 name/outlineLvl 全取空，样式映射建立失败（标题全部识别为 0）。
     */
    private static String childText(Element parent, String... path) {
        Element cur = parent;
        for (String tag : path) {
            Element next = null;
            for (Node n = cur.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (n instanceof Element e && tag.equals(e.getTagName())) {
                    next = e;
                    break;
                }
            }
            if (next == null){ return null; }
            cur = next;
        }
        String text = cur.getTextContent();
        if (text != null && !text.isBlank()){ return text.trim(); }
        String val = cur.getAttribute("w:val");
        return (val == null || val.isEmpty()) ? null : val;
    }
}
