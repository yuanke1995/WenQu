package com.wenqu.ai.service.knowledge;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.parser.DocumentParser;
import com.wenqu.ai.util.FileNameSanitizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 导入来源展开：把「用户选中的一堆文件」摊平成逐篇待入库文档。
 * <p>
 * 三类输入各走一条：
 * <ul>
 *   <li><b>普通文档</b>（pdf/docx/xlsx/…）：原样成为一篇；</li>
 *   <li><b>压缩包</b>：解包后只收支持的文档格式，子目录展平、mac 元数据与隐藏文件静默丢弃、
 *       压缩包内不再嵌套展开；不支持的扩展名（.exe/.rar 之类）作为「跳过」项返回，
 *       让用户看得见自己漏了什么，而不是凭空少几篇；</li>
 *   <li><b>问渠导出的知识库包</b>（zip 内含 manifest.json）：按清单还原标签/描述/url 源，
 *       与逐篇上传同链路入库。</li>
 * </ul>
 * 限额：单篇 200MB（与上传上限一致）、单次 500 篇、单次解压总量 400MB（防压缩炸弹）。
 * 解析器增删格式时本类的准入自动跟随 {@link DocumentParser#supports}，不另存白名单。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KbArchiveExpander {

    /** 单次导入的文档数上限（防畸形包撑爆解析队列） */
    public static final int MAX_FILES = 500;
    /** 单篇源文件上限（与上传大小上限一致） */
    public static final long MAX_FILE_BYTES = 200L * 1024 * 1024;
    /** 单次解压总量上限（防压缩炸弹） */
    private static final long MAX_TOTAL_BYTES = 400L * 1024 * 1024;
    /** 文档名长度上限（保留扩展名截断） */
    private static final int MAX_NAME_CHARS = 180;

    private static final String MANIFEST = "manifest.json";
    private static final String WENQU_FORMAT = "wenqu-kb-export";
    private static final String MAC_META_DIR = "__MACOSX/";
    private static final Set<String> JUNK_NAMES = Set.of(".ds_store", "thumbs.db", "desktop.ini");

    private final List<DocumentParser> parsers;

    /**
     * 一篇待入库文档。
     *
     * @param skipReason 非空表示不导入（不支持的格式/压缩包内嵌套压缩包等），仅用于清单展示
     */
    public record Item(String fileName, String fileType, String description, String tags,
                       String sourceUrl, boolean missingSourceFile, Long size,
                       byte[] bytes, String skipReason) {
        public boolean importable() {
            return skipReason == null;
        }
    }

    /**
     * 展开全部输入。withBytes=false 时只收集清单（预览用），不把文件内容读进内存。
     */
    public List<Item> expand(MultipartFile[] files, boolean withBytes) {
        if (files == null || files.length == 0){ throw new BizException("请选择要导入的文件"); }
        Collector collector = new Collector(withBytes);
        for (MultipartFile file : files) {
            if (file == null || file.isEmpty()){ continue; }
            String name = file.getOriginalFilename();
            if ("zip".equalsIgnoreCase(extOf(name))){ collectZip(file, collector); }
            else { collectPlain(file, collector); }
        }
        if (collector.items.stream().noneMatch(Item::importable)) {
            throw new BizException("没有可导入的文档（支持 " + supportedCsv() + "）");
        }
        return collector.items;
    }

    // ==================== 压缩包 ====================

    private void collectZip(MultipartFile file, Collector collector) {
        byte[] manifestRaw = null;
        List<String> entryNames = new ArrayList<>();
        Map<String, Long> sizes = new LinkedHashMap<>();
        Map<String, byte[]> contents = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(file.getInputStream(), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()){ continue; }
                String name = safeEntryName(entry.getName());
                if (name == null) {
                    log.warn("[KbImport] 压缩包条目名非法，已拒收: {}", entry.getName());
                    continue;
                }
                if (MANIFEST.equals(name)) {
                    manifestRaw = zip.readAllBytes();
                } else if (!isJunk(name)) {
                    entryNames.add(name);
                    sizes.put(name, entry.getSize());
                    if (collector.withBytes) {
                        contents.put(name, zip.readNBytes((int) MAX_FILE_BYTES + 1));
                    }
                }
            }
        } catch (IOException e) {
            throw new BizException("读取压缩包失败：" + e.getMessage());
        }
        if (manifestRaw != null && WENQU_FORMAT.equals(formatOf(manifestRaw))) {
            collectFromManifest(manifestRaw, contents, collector);
            return;
        }
        for (String name : entryNames) {
            collectEntry(name, sizes.get(name), contents.get(name), collector);
        }
    }

    /** 问渠导出包：按清单还原文档（标签/描述/url 源随包走） */
    private void collectFromManifest(byte[] manifestRaw, Map<String, byte[]> contents, Collector collector) {
        JSONObject manifest = JSON.parseObject(new String(manifestRaw, StandardCharsets.UTF_8));
        JSONArray docs = manifest.getJSONArray("documents");
        if (docs == null || docs.isEmpty()){ throw new BizException("导入包里没有文档"); }
        for (int i = 0; i < docs.size(); i++) {
            JSONObject doc = docs.getJSONObject(i);
            String fileName = displayName(doc.getString("fileName"));
            String type = doc.getString("fileType");
            boolean urlDoc = "url".equalsIgnoreCase(type);
            byte[] bytes = urlDoc ? null : contents.get(doc.getString("entry"));
            boolean missing = !urlDoc && (collector.withBytes
                    ? bytes == null : Boolean.TRUE.equals(doc.getBoolean("missingSourceFile")));
            if (bytes != null){ collector.addBytes(bytes.length); }
            collector.add(new Item(fileName, type, doc.getString("description"), doc.getString("tags"),
                    doc.getString("sourceUrl"), missing, bytes == null ? null : (long) bytes.length, bytes, null));
        }
    }

    /** 压缩包内普通条目：只收解析器认的格式，其余按「跳过」返回原因 */
    private void collectEntry(String entryName, Long size, byte[] bytes, Collector collector) {
        String name = displayName(entryName);
        String ext = extOf(name);
        if (ext.isEmpty()){ return; }// README / LICENSE 之类无扩展名条目：静默跳过// README / LICENSE 之类无扩展名条目：静默跳过
        if ("zip".equals(ext)) {
            collector.add(unsupported(name, ext, size, "压缩包内不再展开压缩包"));
            return;
        }
        if (!supports(ext)) {
            collector.add(unsupported(name, ext, size, "不支持的格式 ." + ext));
            return;
        }
        if (bytes != null && bytes.length > MAX_FILE_BYTES) {
            collector.add(unsupported(name, ext, size, "文件超过 200MB"));
            return;
        }
        if (bytes == null && size != null && size > MAX_FILE_BYTES) {
            collector.add(unsupported(name, ext, size, "文件超过 200MB"));
            return;
        }
        if (bytes != null){ collector.addBytes(bytes.length); }
        collector.add(new Item(name, ext, null, null, null, false, size, bytes, null));
    }

    // ==================== 散文件 ====================

    private void collectPlain(MultipartFile file, Collector collector) {
        String name = displayName(file.getOriginalFilename());
        String ext = extOf(name);
        if (ext.isEmpty() || !supports(ext)) {
            collector.add(unsupported(name, ext, file.getSize(), "不支持的格式" + (ext.isEmpty() ? "" : " ." + ext)));
            return;
        }
        if (file.getSize() > MAX_FILE_BYTES) {
            collector.add(unsupported(name, ext, file.getSize(), "文件超过 200MB"));
            return;
        }
        byte[] bytes = null;
        if (collector.withBytes) {
            try {
                bytes = file.getBytes();
            } catch (IOException e) {
                throw new BizException("读取文件失败：" + e.getMessage());
            }
            collector.addBytes(bytes.length);
        }
        collector.add(new Item(name, ext, null, null, null, false, file.getSize(), bytes, null));
    }

    // ==================== 工具 ====================

    /** 是否解析器认的格式（与上传入口同一判据，解析器增删后自动跟随） */
    private boolean supports(String ext) {
        return parsers.stream().anyMatch(p -> p.supports(ext));
    }

    private String supportedCsv() {
        return parsers.stream()
                .flatMap(p -> p.supportedExts().stream())
                .distinct()
                .sorted()
                .collect(java.util.stream.Collectors.joining("/"));
    }

    private Item unsupported(String fileName, String ext, Long size, String reason) {
        return new Item(fileName, ext, null, null, null, false, size, null, reason);
    }

    private static String extOf(String fileName) {
        if (fileName == null){ return ""; }
        int idx = fileName.lastIndexOf('.');
        return idx < 0 ? "" : fileName.substring(idx + 1).toLowerCase(Locale.ROOT);
    }

    /** 显示名：去目录、清洗非法字符、保留扩展名截断 */
    private static String displayName(String raw) {
        String name = raw == null || raw.isBlank() ? "unnamed" : raw.trim().replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        name = FileNameSanitizer.sanitize(name);
        if (name.length() <= MAX_NAME_CHARS){ return name; }
        String ext = extOf(name);
        int keep = Math.max(1, MAX_NAME_CHARS - (ext.isEmpty() ? 0 : ext.length() + 1));
        return name.substring(0, keep) + (ext.isEmpty() ? "" : "." + ext);
    }

    /** zip 条目名安全化：拒绝绝对路径/../ 穿越、盘符与反斜杠；返回 null 表示拒收 */
    private static String safeEntryName(String name) {
        if (name == null || name.isBlank()){ return null; }
        String n = name.replace('\\', '/');
        if (n.startsWith("/") || n.contains("..") || n.contains(":")){ return null; }
        return n;
    }

    /** mac 打包产物（__MACOSX/、._xxx）与系统垃圾文件：静默丢弃，不当作「跳过的文档」 */
    private static boolean isJunk(String entryName) {
        if (entryName.startsWith(MAC_META_DIR)){ return true; }
        String base = entryName.substring(entryName.lastIndexOf('/') + 1);
        if (base.startsWith(".")){ return true; }
        return JUNK_NAMES.contains(base.toLowerCase(Locale.ROOT));
    }

    private static String formatOf(byte[] manifestRaw) {
        try {
            JSONObject manifest = JSON.parseObject(new String(manifestRaw, StandardCharsets.UTF_8));
            return manifest == null ? null : manifest.getString("format");
        } catch (RuntimeException e) {
            // 不是合法 JSON：按「不是问渠包」处理，走通用解包路径
            return null;
        }
    }

    /** 单次导入的累加器：限额、批内同名去重都在这里收口 */
    private static final class Collector {
        private final List<Item> items = new ArrayList<>();
        private final Set<String> usedNames = new HashSet<>();
        private final boolean withBytes;
        private long totalBytes;
        private int importable;

        private Collector(boolean withBytes) {
            this.withBytes = withBytes;
        }

        private void add(Item item) {
            if (!item.importable()) {
                items.add(item);
                return;
            }
            if (importable >= MAX_FILES) {
                throw new BizException("单次最多导入 " + MAX_FILES + " 个文档，请分批导入");
            }
            importable++;
            items.add(new Item(uniqueName(item.fileName()), item.fileType(), item.description(), item.tags(),
                    item.sourceUrl(), item.missingSourceFile(), item.size(), item.bytes(), null));
        }

        private void addBytes(long bytes) {
            totalBytes += bytes;
            if (totalBytes > MAX_TOTAL_BYTES) {
                throw new BizException("压缩包解压后超过 400MB，请分批导入");
            }
        }

        /** 批内同名去重（不同子目录里的同名文件各留一份，后者加序号） */
        private String uniqueName(String name) {
            if (usedNames.add(name.toLowerCase(Locale.ROOT))){ return name; }
            String ext = extOf(name);
            String stem = ext.isEmpty() ? name : name.substring(0, name.length() - ext.length() - 1);
            for (int i = 2; i < 1000; i++) {
                String candidate = stem + " (" + i + ")" + (ext.isEmpty() ? "" : "." + ext);
                if (usedNames.add(candidate.toLowerCase(Locale.ROOT))){ return candidate; }
            }
            return name;
        }
    }
}
