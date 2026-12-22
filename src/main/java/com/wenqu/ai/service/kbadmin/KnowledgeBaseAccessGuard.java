package com.wenqu.ai.service.kbadmin;

import org.springframework.stereotype.Component;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.org.RoleService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;

/**
 * 知识库管理侧访问门槛：管理员判定、库可读/可管理（内置库对管理员放行）、文档可管理。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class KnowledgeBaseAccessGuard {

    private final KnowledgeBaseService kbService;
    private final ResourceVisibilityService visibility;
    private final RoleService roleService;

    public boolean isAdmin() {
        return roleService.isAdminAny(RequestUser.roles());
    }

    private ResourceVisibilityService.Principal principal() {
        return new ResourceVisibilityService.Principal(
                RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
    }

    public boolean canReadKbManagement(KnowledgeBase kb) {
        return visibility.canReadKbManagement(principal(), kb.getBuiltin(), kb.getCreatedBy(), isAdmin());
    }

    public boolean canReadKbManagement(Integer builtin, String createdBy) {
        return visibility.canReadKbManagement(principal(), builtin, createdBy, isAdmin());
    }

    /** 校验"能管理该库"（谁建归谁；内置库对管理员级单独放行）。 */
    public void requireManage(KnowledgeBase kb) {
        if (kb == null) {
            throw new BizException("仅可管理自己创建的知识库");
        }
        if (kb.getBuiltin() != null && kb.getBuiltin() == 1) {
            if (!isAdmin()) {
                throw new BizException("官方内置知识库仅管理员可维护检索/解析设置与向量模型（文档内容随版本自动同步）");
            }
            return;
        }
        if (!visibility.canManage(principal(), kb.getCreatedBy())) {
            throw new BizException("仅可管理自己创建的知识库");
        }
    }

    public KnowledgeBase mustGet(String id) {
        KnowledgeBase kb = kbService.get(id);
        if (kb == null) {
            throw new BizException("知识库不存在");
        }
        return kb;
    }

    /** 文档管理权（创建者），用于移动文档前防越权搬运。 */
    public void requireDocManage(AiDocument doc) {
        if (!visibility.canManage(principal(), doc.getCreatedBy())) {
            throw new BizException("仅可管理自己上传的文档");
        }
    }
}
