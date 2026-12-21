package com.wenqu.ai.parser;

import org.apache.poi.xwpf.usermodel.XWPFDocument;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Docx 文档打开协作者：统一从路径创建 POI XWPFDocument。
 *
 * <p>从 {@link DocxParser} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
final class DocxDocumentOpener {

    private DocxDocumentOpener() {
    }

    static XWPFDocument open(Path file) throws IOException {
        return new XWPFDocument(Files.newInputStream(file));
    }
}
