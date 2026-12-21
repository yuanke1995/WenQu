package com.wenqu.ai.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.document.DocumentService;
import com.wenqu.ai.service.knowledge.KbArchiveExpander;
import com.wenqu.ai.service.knowledge.KbTransferService;
import com.wenqu.ai.service.ops.AuditService;

/**
 * 导出侧「只出纯文件」口径：包内就是各文档源文件本身，平铺根目录、按原名，不带 manifest。
 * 导出只读「库名 + 文档列表 + 源文件」，用桩 mapper 即可，不必起库。
 */
class KbExportPlainFilesTest {

    @TempDir
    Path dataDir;

    @Test
    void exportsPlainFilesWithoutManifest() throws Exception {
        KnowledgeBaseMapper kbMapper = mock(KnowledgeBaseMapper.class);
        AiDocumentMapper docMapper = mock(AiDocumentMapper.class);
        when(kbMapper.selectById("kb1")).thenReturn(kb("kb1", "测试库"));

        List<AiDocument> docs = List.of(
                doc("d1", "报告.docx"),
                doc("d2", "说明.txt"),
                doc("d3", "报告.docx"),        // 同名：导出时加序号
                doc("d4", "某网页"),            // url 文档：快照补 .html
                doc("d5", "缺失.pdf"));         // 源文件不存在：跳过并计数
        when(docMapper.selectList(any())).thenReturn(docs);

        writeSource("d1", "报告.docx", "docx-bytes");
        writeSource("d2", "说明.txt", "txt-bytes");
        writeSource("d3", "报告.docx", "docx-v2");
        writeSource("d4", "某网页", "<html>snapshot</html>");

        KbTransferService svc = service(kbMapper, docMapper);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String summary = svc.exportZip("kb1", out);

        Map<String, String> entries = readZip(out.toByteArray());
        assertThat(entries).doesNotContainKey("manifest.json");
        assertThat(entries.keySet()).containsExactlyInAnyOrder(
                "报告.docx", "说明.txt", "报告 (2).docx", "某网页.html");
        assertThat(entries.get("说明.txt")).isEqualTo("txt-bytes");
        assertThat(entries.get("某网页.html")).isEqualTo("<html>snapshot</html>");
        assertThat(summary).contains("4").contains("1 个源文件缺失");
    }

    // ==================== 夹具 ====================

    private KbTransferService service(KnowledgeBaseMapper kbMapper, AiDocumentMapper docMapper) {
        AppProperties props = new AppProperties();
        props.getImages().setDir(dataDir.toString());
        return new KbTransferService(mock(AuditService.class), kbMapper, docMapper,
                mock(DocumentService.class), new KbArchiveExpander(List.of()), props);
    }

    private static KnowledgeBase kb(String id, String name) {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(id);
        kb.setName(name);
        return kb;
    }

    private static AiDocument doc(String id, String fileName) {
        AiDocument d = new AiDocument();
        d.setId(id);
        d.setKbId("kb1");
        d.setFileName(fileName);
        d.setFileType(fileName.contains(".") ? fileName.substring(fileName.lastIndexOf('.') + 1) : "url");
        d.setDeleted(0);
        return d;
    }

    private void writeSource(String docId, String fileName, String content) throws Exception {
        Path dir = dataDir.resolve("files").resolve(docId);
        Files.createDirectories(dir);
        Files.write(dir.resolve(fileName), content.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, String> readZip(byte[] bytes) throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                out.put(e.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return out;
    }
}
