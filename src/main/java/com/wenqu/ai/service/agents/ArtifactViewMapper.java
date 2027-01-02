package com.wenqu.ai.service.agents;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.model.Artifact;
import com.wenqu.ai.util.FileNameSanitizer;
import com.wenqu.ai.util.PreviewTypes;
import com.wenqu.ai.vo.artifact.ArtifactRowVo;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.retrieval.ImageUrlSigner;

/**
 * 产物视图与命名协作者：列表 DTO 组装、展示名/名字净化、ZIP 条目命名与排序。
 *
 * <p>从 {@link ArtifactService} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
@Component
public class ArtifactViewMapper {

    /** 文件名最大长度（含扩展名） */
    private static final int MAX_NAME_LEN = 80;
    /** 用户重命名显示名最大长度（列宽 120，留余量） */
    private static final int MAX_DISPLAY_NAME_LEN = 60;

    private final ImageUrlSigner imageUrlSigner;
    private final ConfigService configService;
    private final ArtifactFileStore fileStore;

    public ArtifactViewMapper(ImageUrlSigner imageUrlSigner, ConfigService configService,
                              ArtifactFileStore fileStore) {
        this.imageUrlSigner = imageUrlSigner;
        this.configService = configService;
        this.fileStore = fileStore;
    }

    /** 产物保留天数（用户资产档 cleanup.assetRetentionDays，≤0 = 不清理）。 */
    int assetRetentionDays() {
        return configService.getInt("cleanup.assetRetentionDays",
                ConfigDefaults.CLEANUP_ASSET_RETENTION_DAYS);
    }

    /** 视图对象序列化为 JSON（事件下发用）。 */
    String toJson(ArtifactRowVo info) {
        return JSON.toJSONString(info);
    }

    ArtifactRowVo toDto(Artifact row, int retentionDays) {
        return toDto(row, retentionDays, null);
    }

    /**
     * 列表 DTO。加了三样列表页需要、但库里没有现成列的东西：
     * displayName（重命名的显示名，没重命名就回退文件名去后缀）、kind（类型分组）、
     * sessionTitle/sessionExists（来源会话标题与是否还在）。
     */
    ArtifactRowVo toDto(Artifact row, int retentionDays, Map<String, String> sessionTitles) {
        String sid = row.getSessionId();
        boolean hasSession = sid != null && !sid.isBlank() && sessionTitles != null;
        return new ArtifactRowVo(
                row.getId(),
                row.getFilename(),
                // 原始文件名与 filename 同值（兼容旧字段名）
                row.getFilename(),
                displayNameOf(row),
                row.getExt(),
                PreviewTypes.artifactKindOf(row.getExt()),
                PreviewTypes.kindOf(row.getExt()),
                row.getSize(),
                row.getDescription() == null ? "" : row.getDescription(),
                row.getSessionId(),
                hasSession ? sessionTitles.get(sid) : null,
                hasSession && sessionTitles.containsKey(sid),
                // 工作区归属：null=没挂工作区（存量产物）。前端据此分组；**不**把 null 归进任何工作区，
                // 因为"错误归属"比"没挂工作区"更难纠正（用户没法知道系统把哪份文件分错了）
                row.getWorkspaceId(),
                row.getCreateTime() == null ? null : row.getCreateTime().toString(),
                // 预计清理时间：不落库、按当前全局保留天数即时算，保证与 cleanupExpired 口径同源
                // （落库会在管理员改 retentionDays 后变成陈旧数据）；retentionDays ≤ 0 = 永不清理 → null
                expireTimeOf(row, retentionDays),
                imageUrlSigner.signUrl("/ai/" + row.getObjectKey()),
                fileMissingOf(row));
    }

    /**
     * 文件是否已不在磁盘（被清理/丢失）。与 {@link ArtifactService#refreshSignatures} 同一判据：
     * 列表发出去的文件若已不存在，前端还去挂 iframe/img 只会换来反复 404（缩略槽位轮换时反复重试）。
     */
    private boolean fileMissingOf(Artifact row) {
        String key = row.getObjectKey();
        if (key == null || key.isBlank()){ return true; }
        Path file = fileStore.resolveNormalized(key);
        return !file.startsWith(fileStore.baseDir()) || !fileStore.isRegularFile(file);
    }

    /** 按显示名不区分大小写排序（name_asc）。 */
    void sortByName(List<Artifact> rows) {
        rows.sort(Comparator.comparing(ArtifactViewMapper::displayNameOf, String.CASE_INSENSITIVE_ORDER));
    }

    /** 列表展示名：用户重命名优先；否则文件名去掉扩展名（扩展名由类型 chip 单独展示） */
    static String displayNameOf(Artifact row) {
        String dn = row.getDisplayName();
        if (dn != null && !dn.isBlank()){ return dn; }
        return stripExt(row.getFilename());
    }

    /** 去掉最后一个扩展名；无扩展名或点是首字符时原样返回 */
    private static String stripExt(String name) {
        if (name == null){ return ""; }
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /**
     * 重命名显示名：去控制字符、去尾部扩展名（前端不允许改扩展名，用户粘进来时自动剥掉）、限长。
     * 返回 null = 清空显示名（回退原文件名）。
     */
    static String normalizeDisplayName(String raw, String ext) {
        if (raw == null){ return null; }
        String s = raw.replaceAll("\\p{Cntrl}", "").trim();
        if (s.isEmpty()){ return null; }
        if (ext != null && !ext.isBlank()) {
            String suffix = "." + ext.toLowerCase(Locale.ROOT);
            if (s.toLowerCase(Locale.ROOT).endsWith(suffix)) {
                s = s.substring(0, s.length() - suffix.length()).trim();
            }
        }
        if (s.isEmpty()){ return null; }
        return s.length() <= MAX_DISPLAY_NAME_LEN ? s : s.substring(0, MAX_DISPLAY_NAME_LEN);
    }

    /** ZIP 条目名：显示名（或原名去后缀）+ 扩展名；路径分隔符/控制字符替换成下划线 */
    static String zipNameOf(Artifact row) {
        String base = row.getDisplayName() != null && !row.getDisplayName().isBlank()
                ? row.getDisplayName() : stripExt(row.getFilename());
        String ext = row.getExt();
        String name = base + (ext == null || ext.isBlank() ? "" : "." + ext);
        if (name == null || name.isBlank() || ".".equals(name) || "..".equals(name)){ return "artifact"; }
        String cleaned = FileNameSanitizer.sanitize(name, 120);
        return "unnamed".equals(cleaned) ? "artifact" : cleaned;
    }

    /** 同名条目自动加 (1)(2)…，避免解压时互相覆盖 */
    static String uniqueZipName(String name, Set<String> used) {
        if (!used.contains(name)) {
            used.add(name);
            return name;
        }
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        int n = 1;
        String candidate;
        do {
            candidate = base + "(" + n + ")" + ext;
            n++;
        } while (used.contains(candidate));
        used.add(candidate);
        return candidate;
    }

    /** 预计清理时间（ISO 字符串）；永不清理或无创建时间返回 null。 */
    private static String expireTimeOf(Artifact row, int retentionDays) {
        if (retentionDays <= 0 || row.getCreateTime() == null){ return null; }
        return row.getCreateTime().plusDays(retentionDays).toString();
    }

    static String extOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot + 1).toLowerCase() : "";
    }

    static String trimTo(String s, int max) {
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }

    /** 净化文件名：去路径/非法字符、限长、强约束扩展名。返回 null 表示不合法。 */
    String sanitizeFilename(String name, Set<String> allowedExts) {
        if (name == null || name.isBlank()){ return null; }
        String trimmed = name.trim();
        if (trimmed.length() > MAX_NAME_LEN) {
            trimmed = trimmed.substring(0, MAX_NAME_LEN);
        }
        // 去路径分隔符与危险字符，防目录穿越/命令注入；保留名与尾部点空格由统一工具处理
        String cleaned = FileNameSanitizer.sanitize(trimmed, MAX_NAME_LEN);
        if ("unnamed".equals(cleaned)){ return null; }
        // 强制扩展名白名单
        int dot = cleaned.lastIndexOf('.');
        String ext = dot > 0 ? cleaned.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        if (!allowedExts.contains(ext)) {
            // 无扩展名 → 默认 .md；非法扩展名 → 拒绝
            if (ext.isEmpty()) {
                cleaned = cleaned + ".md";
            } else {
                return null;
            }
        }
        return cleaned;
    }
}
