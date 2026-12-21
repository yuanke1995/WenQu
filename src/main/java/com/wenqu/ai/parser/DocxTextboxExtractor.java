package com.wenqu.ai.parser;

import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Docx 文本框旁注文字提取协作者：解析 w:txbxContent 内的段落文本。
 *
 * <p>从 {@link DocxParser} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
final class DocxTextboxExtractor {

    private static final Logger LOG = LoggerFactory.getLogger(DocxParser.class);

    /** WordprocessingML 命名空间（文本框 DOM 提取用） */
    private static final String W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";

    private DocxTextboxExtractor() {
    }

    /**
     * 段落内文本框（w:txbxContent）旁注文字：POI getText() 只覆盖 run 直挂文本；
     * WPS/Word 常用"文本框"承载图注/旁注，此前整段丢失。各内嵌段落按行拼接返回，
     * 由调用方追加到主文本后（文本框相对正文无强顺序语义，近似位置足够 RAG 用）。
     */
    static String textboxExtraText(XWPFParagraph p) {
        try {
            Node node = p.getCTP().getDomNode();
            if (!(node instanceof Element el)){ return ""; }
            NodeList boxes = el.getElementsByTagNameNS(W_NS, "txbxContent");
            if (boxes.getLength() == 0){ return ""; }
            StringBuilder sb = new StringBuilder();
            for (int b = 0; b < boxes.getLength(); b++) {
                NodeList paras = ((Element) boxes.item(b)).getElementsByTagNameNS(W_NS, "p");
                for (int i = 0; i < paras.getLength(); i++) {
                    String pt = textBoxParagraphText((Element) paras.item(i));
                    if (pt.isEmpty()){ continue; }
                    if (sb.length() > 0){ sb.append('\n'); }
                    sb.append(pt);
                }
            }
            return sb.toString();
        } catch (Exception e) {
            LOG.debug("文本框文本提取失败（忽略）: {}", e.getMessage());
            return "";
        }
    }

    /** 文本框内单个 w:p 的纯文本（按文档序拼接 w:t；近似处理：不建模 tab/br 布局） */
    private static String textBoxParagraphText(Element pEl) {
        NodeList ts = pEl.getElementsByTagNameNS(W_NS, "t");
        if (ts.getLength() == 0){ return ""; }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ts.getLength(); i++) {
            sb.append(ts.item(i).getTextContent());
        }
        return sb.toString().trim();
    }
}
