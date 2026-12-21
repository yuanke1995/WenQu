package com.wenqu.ai.service;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.parser.DocumentParser;
import com.wenqu.ai.service.knowledge.KbArchiveExpander;

/**
 * 导入来源展开：散文件 / 任意 zip / 问渠导出包三条路各走一遍，
 * 覆盖「跳过项可见」「子目录展平」「垃圾文件静默丢弃」「批内同名去重」。
 */
class KbArchiveExpanderTest {

    private final KbArchiveExpander expander = new KbArchiveExpander(List.of(new FakeParser()));

    /** 只认 txt/pdf/docx，模拟真实解析器的准入面 */
    private static final class FakeParser implements DocumentParser {
        @Override
        public boolean supports(String ext) {
            return Set.of("txt", "pdf", "docx").contains(ext);
        }

        @Override
        public Set<String> supportedExts() {
            return Set.of("txt", "pdf", "docx");
        }

        @Override
        public List<com.wenqu.ai.model.Chunk> parse(java.nio.file.Path file, String fileName, String docId) {
            return List.of();
        }
    }

    private static MockMultipartFile plain(String name, String content) {
        return new MockMultipartFile("file", name, null, content.getBytes(StandardCharsets.UTF_8));
    }

    private static MockMultipartFile zip(String name, String... entries) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            for (int i = 0; i < entries.length; i += 2) {
                z.putNextEntry(new ZipEntry(entries[i]));
                z.write(entries[i + 1].getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return new MockMultipartFile("file", name, null, out.toByteArray());
    }

    @Test
    void plainFilesKeepNameAndOrder() {
        List<KbArchiveExpander.Item> items = expander.expand(
                new MockMultipartFile[]{plain("a.txt", "x"), plain("b.pdf", "y")}, true);

        assertThat(items).extracting(KbArchiveExpander.Item::fileName).containsExactly("a.txt", "b.pdf");
        assertThat(items).allMatch(KbArchiveExpander.Item::importable);
        assertThat(items.get(0).bytes()).isEqualTo("x".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void unsupportedPlainFileBecomesVisibleSkip() {
        List<KbArchiveExpander.Item> items = expander.expand(
                new MockMultipartFile[]{plain("a.txt", "x"), plain("b.exe", "y")}, true);

        assertThat(items).hasSize(2);
        assertThat(items.get(1).importable()).isFalse();
        assertThat(items.get(1).skipReason()).contains(".exe");
    }

    @Test
    void genericZipFlattensSubdirsAndDropsJunk() {
        MockMultipartFile archive = zip("docs.zip",
                "report.txt", "r",
                "nested/deep/合同.docx", "c",
                "__MACOSX/._report.txt", "junk",
                ".DS_Store", "junk",
                "notes.md", "unsupported");

        List<KbArchiveExpander.Item> items = expander.expand(new MockMultipartFile[]{archive}, true);

        assertThat(items).extracting(KbArchiveExpander.Item::fileName)
                .containsExactly("report.txt", "合同.docx", "notes.md");
        assertThat(items.get(0).importable()).isTrue();
        assertThat(items.get(1).importable()).isTrue();
        assertThat(items.get(2).importable()).isFalse();
    }

    @Test
    void nestedZipIsSkippedNotExpanded() {
        List<KbArchiveExpander.Item> items = expander.expand(
                new MockMultipartFile[]{zip("outer.zip", "inner.zip", "x", "a.txt", "y")}, true);

        assertThat(items).hasSize(2);
        assertThat(items.get(0).fileName()).isEqualTo("inner.zip");
        assertThat(items.get(0).skipReason()).contains("压缩包内不再展开");
        assertThat(items.get(1).importable()).isTrue();
    }

    @Test
    void wenquManifestZipRestoresTagsAndUrlDocs() {
        String manifest = """
                {"format":"wenqu-kb-export","version":1,"documents":[
                  {"fileName":"a.txt","fileType":"txt","tags":"制度","entry":"files/1/a.txt"},
                  {"fileName":"某网页","fileType":"url","sourceUrl":"https://example.com/x"}]}
                """;
        MockMultipartFile archive = zip("kb.zip", "manifest.json", manifest, "files/1/a.txt", "hello");

        List<KbArchiveExpander.Item> items = expander.expand(new MockMultipartFile[]{archive}, true);

        assertThat(items).hasSize(2);
        assertThat(items.get(0).fileName()).isEqualTo("a.txt");
        assertThat(items.get(0).tags()).isEqualTo("制度");
        assertThat(items.get(0).bytes()).isEqualTo("hello".getBytes(StandardCharsets.UTF_8));
        assertThat(items.get(1).sourceUrl()).isEqualTo("https://example.com/x");
        assertThat(items.get(1).importable()).isTrue();
    }

    @Test
    void sameNameInDifferentDirsGetsSuffix() {
        MockMultipartFile archive = zip("a.zip", "x/report.txt", "1", "y/report.txt", "2");

        List<KbArchiveExpander.Item> items = expander.expand(new MockMultipartFile[]{archive}, true);

        assertThat(items).extracting(KbArchiveExpander.Item::fileName)
                .containsExactly("report.txt", "report (2).txt");
    }

    @Test
    void pathTraversalEntriesAreRejected() {
        MockMultipartFile archive = zip("evil.zip", "../etc/passwd.txt", "x", "ok.txt", "y");

        List<KbArchiveExpander.Item> items = expander.expand(new MockMultipartFile[]{archive}, true);

        assertThat(items).extracting(KbArchiveExpander.Item::fileName).containsExactly("ok.txt");
    }

    @Test
    void emptyOrAllUnsupportedInputFailsLoud() {
        assertThatThrownBy(() -> expander.expand(new MockMultipartFile[]{}, true))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("请选择");
        assertThatThrownBy(() -> expander.expand(new MockMultipartFile[]{plain("a.exe", "x")}, true))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("没有可导入的文档");
    }

    @Test
    void previewModeDoesNotLoadBytes() {
        List<KbArchiveExpander.Item> items = expander.expand(
                new MockMultipartFile[]{zip("a.zip", "a.txt", "hello")}, false);

        assertThat(items).hasSize(1);
        assertThat(items.get(0).bytes()).isNull();
    }
}
