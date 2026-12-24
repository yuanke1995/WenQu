package com.wenqu.ai.service.document;

import java.util.LinkedHashSet;
import java.util.Set;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.org.RoleService;
import com.wenqu.ai.util.ClientIp;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;

/**
 * 文档域访问门槛与请求辅助：文档可读/可管理、回收站管理权、目标库管理权、上传大小与限流身份。
 * 权限口径与原 DocumentController 保持逐字一致（自建自管、内置库管理侧仅管理员可读）。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class DocumentAccessGuard {

    private final DocumentService documentService;
    private final KnowledgeBaseService kbService;
    private final ResourceVisibilityService visibility;
    private final RoleService roleService;

    private ResourceVisibilityService.Principal principal() {
        return new ResourceVisibilityService.Principal(
                RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
    }

    /** 当前身份是否管理员级。 */
    public boolean isAdmin() {
        return roleService.isAdminAny(RequestUser.roles());
    }

    /** 按创建者判定管理权（文档/回收站行过滤用）。 */
    public boolean canManageCreatedBy(String createdBy) {
        return visibility.canManage(principal(), createdBy);
    }

    /** 文档管理权：创建者（谁建归谁）。 */
    public void requireDocManage(AiDocument doc) {
        if (doc == null) {
            throw new BizException("文档不存在");
        }
        if (!visibility.canManage(principal(), doc.getCreatedBy())) {
            throw new BizException("仅可管理自己上传的文档");
        }
    }

    /**
     * 回收站行的管理权校验：管理员可管理其可见的全部回收站行（与 recycle 列表的
     * 「管理员全量」口径一致），普通用户仍只能管理自己上传的文档。回收站行对
     * {@code selectById} 恒为 null，只能走 getRecycled；取不到时给出专属原因——
     * 批量接口逐项回报失败原因，说成「文档不存在」会被读成权限问题。
     */
    public void requireRecycledManage(String id) {
        AiDocument doc = documentService.getRecycled(id);
        if (doc == null) {
            throw new BizException("回收站中没有该文档（可能已被彻底删除）");
        }
        if (isAdmin()) {
            return;
        }
        requireDocManage(doc);
    }

    /** 文档可读：所属库可见（个人默认库=归属人私有；谁建归谁）；不可见按不存在处理。 */
    public void requireDocRead(AiDocument doc) {
        if (doc == null) {
            throw new BizException("文档不存在");
        }
        if (doc.getKbId() != null) {
            var kb = kbService.get(doc.getKbId());
            if (kb == null || !visibility.canReadKbManagement(principal(), kb.getBuiltin(), kb.getCreatedBy(),
                    isAdmin())) {
                throw new BizException("文档不存在");
            }
        }
    }

    /** 目标库管理权（上传/移动的落点校验；kbId 空=默认库，同样按归属判定）。 */
    public void requireKbManage(String kbId) {
        String id = (kbId == null || kbId.isBlank()) ? kbService.defaultId(RequestUser.uid()) : kbId;
        var kb = id == null ? null : kbService.get(id);
        // 官方内置库在权限上本就无人可管（createdBy=system），这里给出专属原因，避免误读成权限配置问题
        if (kb != null && kb.getBuiltin() != null && kb.getBuiltin() == 1) {
            throw new BizException("「" + kb.getName() + "」为官方内置知识库，内容由系统随版本同步，不接受上传");
        }
        if (kb == null || !visibility.canManage(principal(), kb.getCreatedBy())) {
            throw new BizException("仅可向自己创建的知识库上传文档");
        }
    }

    /** 知识库管理侧可读（含内置库仅管理员可读）。 */
    public boolean canReadKb(String kbId) {
        var kb = kbService.get(kbId);
        return kb != null && visibility.canReadKbManagement(principal(), kb.getBuiltin(), kb.getCreatedBy(),
                isAdmin());
    }

    /** 当前身份管理侧可见的知识库 id 集合（内置库只进管理员集合）。 */
    public Set<String> visibleKbManagementIds() {
        var p = principal();
        boolean admin = isAdmin();
        Set<String> ids = new LinkedHashSet<>();
        for (var kb : kbService.list()) {
            if (visibility.canReadKbManagement(p, kb.getBuiltin(), kb.getCreatedBy(), admin)) {
                ids.add(kb.getId());
            }
        }
        return ids;
    }

    /** 当前用户默认知识库 id（kb_id 为空的历史文档按默认库语义归位）。 */
    public String defaultKbId() {
        return kbService.defaultId(RequestUser.uid());
    }

    /** 上传大小业务校验（平台固定 256MB；multipart 物理上限由容器兜底）。 */
    public void checkUploadSize(MultipartFile file) {
        long limit = ConfigDefaults.UPLOAD_MAX_FILE_SIZE_BYTES;
        if (limit > 0 && file.getSize() > limit) {
            throw new BizException("文件大小超过上限 " + fmtSize(limit) + "!");
        }
    }

    private String fmtSize(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) {
            return String.format("%.1fGB", bytes / (1024.0 * 1024 * 1024));
        }
        return String.format("%.0fMB", bytes / (1024.0 * 1024));
    }

    /** 限流维度标识：有用户身份用 user:xxx，否则落到 IP 维度。 */
    public String rateIdentity(HttpServletRequest request) {
        String uid = RequestUser.uid();
        if (!RequestUser.SYSTEM.equals(uid)) {
            return "user:" + uid;
        }
        return "ip:" + ClientIp.of(request);
    }
}
