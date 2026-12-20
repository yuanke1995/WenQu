package com.wenqu.ai.service.knowledge;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.service.KnowledgeBaseService;
import com.wenqu.ai.service.ResourceVisibilityService;
import com.wenqu.ai.service.RoleService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 知识块访问门槛：文档可读/可管理判定、按 id 取块（404 统一文案）与块→文档解析。
 * 权限语义与原文一致：文档跟随所属库（谁建归谁），内置库管理侧仅管理员可读。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class KnowledgeAccessGuard {

    private final KnowledgeBaseService kbService;
    private final ResourceVisibilityService visibility;
    /** 官方内置库的知识块在管理侧仅管理员可读（判定用） */
    private final RoleService roleService;
    private final KnowledgeMapper knowledgeMapper;
    private final AiDocumentMapper documentMapper;

    private ResourceVisibilityService.Principal principal() {
        return new ResourceVisibilityService.Principal(
                RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
    }

    /** 文档可读（列块/搜索命中的门槛）：文档跟随所属库（谁建归谁）。 */
    public void requireDocReadable(AiDocument doc) {
        if (doc == null) {
            throw new BizException("无权访问该文档的知识块");
        }
        if (doc.getKbId() != null) {
            var kb = kbService.get(doc.getKbId());
            if (kb == null || !visibility.canReadKbManagement(principal(), kb.getBuiltin(), kb.getCreatedBy(),
                    roleService.isAdminAny(RequestUser.roles()))) {
                throw new BizException("无权访问该文档的知识块");
            }
        }
    }

    /** 文档可管理（改块/删块的门槛）：创建者（谁建归谁）。 */
    public void requireDocManageable(AiDocument doc) {
        if (doc == null || !visibility.canManage(principal(), doc.getCreatedBy())) {
            throw new BizException("仅可管理自己上传的文档的知识块");
        }
    }

    /** 按 id 取块；不存在统一 404。 */
    public Knowledge requireChunk(String id) {
        Knowledge k = knowledgeMapper.selectById(id);
        if (k == null) {
            throw new BizException(404, "知识块不存在");
        }
        return k;
    }

    /** 按文档 id 取文档（可空，空由 requireDocReadable 拒绝）。 */
    public AiDocument findDoc(String docId) {
        return documentMapper.selectById(docId);
    }

    /** 块关联的文档（无 docId 返回 null）。 */
    public AiDocument docOfChunk(Knowledge k) {
        return (k == null || k.getDocId() == null || k.getDocId().isBlank())
                ? null : documentMapper.selectById(k.getDocId());
    }

    /** 块管理门槛校验：取块所属文档并判可管理。 */
    public void requireChunkManageable(Knowledge k) {
        requireDocManageable(docOfChunk(k));
    }
}
