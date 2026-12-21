package com.wenqu.ai.service.agents;

import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.sandbox.SandboxPaths;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 产物文件存储协作者：产物根目录解析、落盘、读取、删除、ZIP 流式写出与分片目录计算。
 *
 * <p>从 {@link ArtifactService} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
@Component
public class ArtifactFileStore {

    private final AppProperties properties;

    public ArtifactFileStore(AppProperties properties) {
        this.properties = properties;
    }

    /** 产物根目录（可访问根卷的绝对规范路径）。 */
    Path baseDir() {
        return Paths.get(properties.getImages().getDir()).toAbsolutePath().normalize();
    }

    /** 按 objectKey 拼出产物根目录下的（未 normalize）路径。 */
    Path resolve(String objectKey) {
        return baseDir().resolve(objectKey);
    }

    /** 按 objectKey 拼出归一化后的路径。 */
    Path resolveNormalized(String objectKey) {
        return baseDir().resolve(objectKey).normalize();
    }

    /** 将字节内容写入产物对象路径（自动创建父目录）。 */
    void write(String objectKey, byte[] bytes) throws IOException {
        Path file = baseDir().resolve(objectKey);
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
    }

    /** 文件是否存在且为普通文件。 */
    boolean isRegularFile(Path file) {
        return Files.isRegularFile(file);
    }

    /** 删除产物对象文件（不存在不报错）。 */
    void deleteObjectKey(String objectKey) throws IOException {
        Files.deleteIfExists(baseDir().resolve(objectKey));
    }

    /** 流式写出 ZIP：逐个文件复制，不把整包读进内存。 */
    void writeZip(List<ArtifactService.ZipItem> items, OutputStream out) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (ArtifactService.ZipItem item : items) {
                zip.putNextEntry(new ZipEntry(item.entryName()));
                Files.copy(item.file(), zip);
                zip.closeEntry();
            }
        }
    }

    /** 读取文本产物（最多 cap 字节），截断时去掉末尾半个汉字留下的替换符。 */
    TextRead readText(Path file, int cap) throws IOException {
        long size = Files.size(file);
        byte[] buf = new byte[(int) Math.min(size, cap)];
        int got;
        try (InputStream in = Files.newInputStream(file)) {
            got = in.readNBytes(buf, 0, buf.length);
        }
        boolean truncated = size > buf.length;
        String content = new String(buf, 0, got, StandardCharsets.UTF_8);
        // 截在半个汉字中间时末尾会剩一个替换符，留着像文件坏了
        if (truncated && !content.isEmpty()
                && content.charAt(content.length() - 1) == '\uFFFD') {
            content = content.substring(0, content.length() - 1);
        }
        return new TextRead(size, truncated, content);
    }

    /** 成员产物分片根（{@code {images.dir}/artifacts/{uid}}）。 */
    Path userArtifactDir(String uid) {
        return baseDir().resolve("artifacts").resolve(SandboxPaths.uidDirname(uid));
    }

    /** 文本产物读取结果：原始大小、是否截断、按 UTF-8 解码后的内容。 */
    record TextRead(long size, boolean truncated, String content) {}
}
