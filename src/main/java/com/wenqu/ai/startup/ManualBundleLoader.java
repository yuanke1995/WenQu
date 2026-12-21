package com.wenqu.ai.startup;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * 读取随包分发的 classpath:manual/*.md 手册文件。
 */
@Slf4j
final class ManualBundleLoader {

    private ManualBundleLoader() {
    }

    /** 读取 classpath:manual/*.md（按文件名排序，编号前缀即篇目顺序） */
    static List<ManualSeedService.ManualFile> loadBundledFiles() {
        List<ManualSeedService.ManualFile> out = new ArrayList<>();
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:manual/*.md");
            for (Resource r : resources) {
                String name = r.getFilename();
                if (name == null || !name.toLowerCase().endsWith(".md")) {
                    continue;
                }
                byte[] bytes = r.getContentAsByteArray();
                if (bytes.length == 0) {
                    continue;
                }
                out.add(new ManualSeedService.ManualFile(name, bytes, sha256Hex(bytes)));
            }
        } catch (Exception e) {
            log.error("[ManualSeed] 读取 classpath 手册资源失败: {}", e.getMessage(), e);
        }
        out.sort((a, b) -> a.fileName().compareTo(b.fileName()));
        return out;
    }

    private static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder(64);
            for (byte b : md.digest(data)) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(data.length);
        }
    }
}
