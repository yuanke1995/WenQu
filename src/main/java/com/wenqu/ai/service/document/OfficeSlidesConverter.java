package com.wenqu.ai.service.document;

import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextShape;

import java.io.ByteArrayInputStream;
import java.io.IOException;

/** pptx 纯 POI 转换：逐页文本提取与 HTML 渲染。 */
final class OfficeSlidesConverter {

    private OfficeSlidesConverter() {
    }

    static String toText(byte[] input) throws IOException {
        try (XMLSlideShow slideShow = new XMLSlideShow(new ByteArrayInputStream(input))) {
            StringBuilder sb = new StringBuilder();
            int idx = 1;
            for (XSLFSlide slide : slideShow.getSlides()) {
                sb.append("### 第 ").append(idx++).append(" 页\n");
                for (XSLFShape shape : slide.getShapes()) {
                    if (shape instanceof XSLFTextShape t) {
                        String text = t.getText();
                        if (text != null && !text.isBlank()){ sb.append(text).append('\n'); }
                    }
                }
                sb.append('\n');
            }
            return sb.toString();
        }
    }

    static String toHtml(byte[] input) throws IOException {
        try (XMLSlideShow slideShow = new XMLSlideShow(new ByteArrayInputStream(input))) {
            StringBuilder sb = new StringBuilder();
            int idx = 1;
            for (XSLFSlide slide : slideShow.getSlides()) {
                sb.append("<section><h3>第 ").append(idx++).append(" 页</h3>");
                for (XSLFShape shape : slide.getShapes()) {
                    if (shape instanceof XSLFTextShape t) {
                        appendTextParagraphs(sb, t.getText());
                    }
                }
                sb.append("</section>");
            }
            return OfficeHtmlUtils.page(sb.toString());
        }
    }

    private static void appendTextParagraphs(StringBuilder sb, String text) {
        if (text == null || text.isBlank()){ return; }
        for (String line : text.split("\\r?\\n")) {
            sb.append("<p>").append(OfficeHtmlUtils.escapeHtml(line)).append("</p>");
        }
    }
}
