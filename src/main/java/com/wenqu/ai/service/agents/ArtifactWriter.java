package com.wenqu.ai.service.agents;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import com.wenqu.ai.mapper.ArtifactMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Artifact;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.util.PreviewTypes;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.service.retrieval.ImageUrlSigner;
import lombok.extern.slf4j.Slf4j;

/**
 * 产物写入协作者：校验文件名/内容/大小，落盘、落库、登记会话清单并通知时间线监听。
 *
 * <p>从 {@link ArtifactService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Slf4j
@Component
public class ArtifactWriter {

    /** 允许生成的文本产物扩展名（小写，无点）：与「能预览」同源，见 {@link PreviewTypes#TEXT_ARTIFACT_EXTS} */
    private static final Set<String> ALLOWED_EXTS = PreviewTypes.TEXT_ARTIFACT_EXTS;
    /** 字节级产物的扩展名白名单（沙盒文件交付）：在文本白名单上放宽到图片/PDF/Office/压缩包 */
    private static final Set<String> ALLOWED_EXTS_BINARY = PreviewTypes.FILE_DELIVERY_EXTS;
    /** 单文件内容上限（约 1MB，防止工具把超大内容写盘占满磁盘） */
    private static final int MAX_BYTES = 1024 * 1024;
    /** 产物说明最大长度（列宽 255，留余量） */
    private static final int MAX_DESC_LEN = 200;

    private final ArtifactFileStore fileStore;
    private final ArtifactViewMapper viewMapper;
    private final ImageUrlSigner imageUrlSigner;
    private final ArtifactMapper artifactMapper;
    private final SessionMapper sessionMapper;
    private final WorkspaceService projectService;

    public ArtifactWriter(ArtifactFileStore fileStore, ArtifactViewMapper viewMapper,
                          ImageUrlSigner imageUrlSigner, ArtifactMapper artifactMapper,
                          SessionMapper sessionMapper, WorkspaceService projectService) {
        this.fileStore = fileStore;
        this.viewMapper = viewMapper;
        this.imageUrlSigner = imageUrlSigner;
        this.artifactMapper = artifactMapper;
        this.sessionMapper = sessionMapper;
        this.projectService = projectService;
    }

    /**
     * 生成产物：写盘 + 落库（归属取会话的 user_id），返回可访问（已签名）的 URL。
     * 文件名为空/非法/扩展名不在白名单时抛 IllegalArgumentException（fail-loud，调用方转为工具错误返回）。
     *
     * @return { id, url, filename, ext, preview, size, description }
     */
    Map<String, Object> write(String sessionId, String filename, String content, String description) {
        return writeBytes(sessionId, filename,
                (content == null ? "" : content).getBytes(StandardCharsets.UTF_8), description, ALLOWED_EXTS);
    }

    /**
     * 字节级产物写入（沙盒文件交付 {@code deliver_artifact} 用）：与文本产物同一套落盘/登记/推送约定，
     * 差异仅在扩展名白名单放宽到沙盒典型输出（py/png/xlsx/zip 等），大小上限同为 1MB。
     *
     * @return { id, url, filename, ext, preview, size, description }
     */
    Map<String, Object> writeBytes(String sessionId, String filename, byte[] bytes, String description) {
        return writeBytes(sessionId, filename, bytes, description, ALLOWED_EXTS_BINARY);
    }

    private Map<String, Object> writeBytes(String sessionId, String filename, byte[] bytes,
                                           String description, Set<String> allowedExts) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("缺少会话标识");
        }
        String safeName = validateFilename(filename, allowedExts);
        validateContent(bytes);
        String uid = resolveOwner(sessionId);
        String id = UUID.randomUUID().toString().replace("-", "");
        String month = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMM"));
        // id 前缀 + 用户/月份分片：既防同名覆盖，也避免单目录堆到几十万文件
        String objectKey = "artifacts/" + uid + "/" + month + "/" + id + "_" + safeName;
        persistBytes(objectKey, bytes, sessionId, safeName);

        String ext = ArtifactViewMapper.extOf(safeName);
        ArtifactDraft draft = new ArtifactDraft(id, uid, sessionId, safeName, ext, bytes.length,
                objectKey, description);
        Artifact row = buildArtifactRow(draft);
        artifactMapper.insert(row);

        String rawUrl = "/ai/" + objectKey;
        Map<String, Object> info = buildArtifactInfo(id, rawUrl, draft, row.getDescription());
        registerSessionEntry(sessionId, info, rawUrl, safeName);
        return info;
    }

    /** 文件名净化 + 扩展名白名单校验，不合法直接 fail-loud。 */
    private String validateFilename(String filename, Set<String> allowedExts) {
        String safeName = viewMapper.sanitizeFilename(filename, allowedExts);
        if (safeName == null) {
            throw new IllegalArgumentException("产物文件名不合法或扩展名不支持（支持 "
                    + PreviewTypes.extListHint(allowedExts) + "）");
        }
        return safeName;
    }

    /** 内容非空且不超过单文件上限。 */
    private static void validateContent(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("产物内容为空");
        }
        if (bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("产物内容过大（超过 1MB）");
        }
    }

    /** 原图字节落盘，失败转统一错误。 */
    private void persistBytes(String objectKey, byte[] bytes, String sessionId, String safeName) {
        try {
            fileStore.write(objectKey, bytes);
        } catch (IOException e) {
            log.warn("[FAIL-LOUD] 产物落盘失败 session={} file={}: {}", sessionId, safeName, e.getMessage());
            throw new IllegalStateException("产物保存失败: " + e.getMessage());
        }
    }

    /** 一次产物落盘/落库所需字段（id、归属、会话、文件名、扩展名、大小、对象键与描述）。 */
    private record ArtifactDraft(String id, String uid, String sessionId, String safeName, String ext,
                                 int size, String objectKey, String description) {
    }

    /** 构造产物库表行（归属取会话用户、工作区由会话反推）。 */
    private Artifact buildArtifactRow(ArtifactDraft draft) {
        Artifact row = new Artifact();
        row.setId(draft.id());
        row.setUid(draft.uid());
        row.setSessionId(draft.sessionId());
        // 工作区归属：由会话反推（sessionId 这里已在手，不需要改任何方法签名）。
        // 解析不到 = 没挂工作区（null 是一等状态），不影响落库与下载。
        row.setWorkspaceId(projectService.workspaceIdOfSession(draft.sessionId()));
        row.setFilename(draft.safeName());
        row.setExt(draft.ext());
        row.setSize(draft.size());
        row.setObjectKey(draft.objectKey());
        row.setDescription(draft.description() == null || draft.description().isBlank() ? null
                : ArtifactViewMapper.trimTo(draft.description(), MAX_DESC_LEN));
        row.setDeleted(0);
        row.setCreateTime(LocalDateTime.now());
        return row;
    }

    /** 构造下发用产物信息（url 已签名）。 */
    private Map<String, Object> buildArtifactInfo(String id, String rawUrl, ArtifactDraft draft,
                                                  String description) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("id", id);
        info.put("url", imageUrlSigner.signUrl(rawUrl));
        info.put("filename", draft.safeName());
        info.put("ext", draft.ext());
        info.put("preview", PreviewTypes.kindOf(draft.ext()));
        info.put("size", draft.size());
        info.put("description", description == null ? "" : description);
        return info;
    }

    /** 记入会话产物清单（存原始 URL）并通知时间线监听。 */
    private void registerSessionEntry(String sessionId, Map<String, Object> info, String rawUrl, String safeName) {
        // 记录到会话产物清单（原始 URL 存内存，下发时再签名——与图片同惯例：库里存原始、展示层签名）
        Map<String, Object> entry = new LinkedHashMap<>(info);
        entry.put("url", rawUrl);
        List<Map<String, Object>> list = ArtifactService.sessionArtifacts(sessionId);
        int artifactIndex;
        synchronized (list) {
            list.add(entry);
            artifactIndex = list.size() - 1;
        }
        // 通知主流程：产物在时间线上的位置（下标）——监听缺失（非问答链路写入）时跳过，不影响交付
        java.util.function.BiConsumer<String, Integer> listener = ArtifactService.artifactListener(sessionId);
        if (listener != null) {
            try {
                listener.accept(sessionId, artifactIndex);
            } catch (Exception e) {
                log.warn("[ARTIFACT] 时间线登记失败（不影响交付）session={} file={}: {}",
                        sessionId, safeName, e.getMessage());
            }
        }
    }

    /** 产物归属用户 = 产生它的会话的 user_id（会话是归属的单一来源，工具不需要另传 uid） */
    private String resolveOwner(String sessionId) {
        Session session = sessionMapper.selectById(sessionId);
        String uid = session == null ? null : session.getUserId();
        if (uid == null || uid.isBlank()) {
            throw new IllegalStateException("无法确定产物归属：会话 " + sessionId + " 不存在或缺少归属用户");
        }
        return uid;
    }
}
