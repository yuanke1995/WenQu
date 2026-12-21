package com.wenqu.ai.parser;

import org.apache.poi.xwpf.usermodel.BodyElementType;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFPicture;
import org.apache.poi.xwpf.usermodel.XWPFRun;

import java.util.HashSet;
import java.util.Set;

/**
 * Docx 图片预扫描协作者：统计段落内嵌图片总数（类型过滤→去重→maxImages 截断），供图片进度上报。
 *
 * <p>从 {@link DocxParser} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
final class DocxImageScanner {

    private DocxImageScanner() {
    }

    /**
     * 预扫描文档段落内嵌图片总数（与 handlePicture 同构过滤：类型→去重→maxImages 截断），供进度上报
     */
    static int countImages(XWPFDocument document, DocxImageHandler imageHandler) {
        int total = 0;
        int maxImages = imageHandler.maxImages();
        Set<Long> seen = new HashSet<>();
        outer:
        for (IBodyElement element : document.getBodyElements()) {
            if (element.getElementType() != BodyElementType.PARAGRAPH){ continue; }
            for (XWPFRun run : ((XWPFParagraph) element).getRuns()) {
                for (XWPFPicture pic : run.getEmbeddedPictures()) {
                    String ext = pic.getPictureData().suggestFileExtension().toLowerCase();
                    if (!imageHandler.isAllowedExt(ext)){ continue; }
                    if (!seen.add(pic.getPictureData().getChecksum())){ continue; }
                    total++;
                    if (maxImages > 0 && total >= maxImages){ break outer; }
                }
            }
        }
        return total;
    }
}
