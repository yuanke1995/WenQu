package com.wenqu.ai.service.kbapi;

import com.wenqu.ai.config.SecurityConfig;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.auth.ApiKeyService;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.org.RoleService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * 知识库对外 API 访问门槛：API Key scope 校验、Key id 读取与资源可见性判定。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class KbApiAccessGuard {

    private final ApiKeyService apiKeyService;
    private final RoleService roleService;
    private final ResourceVisibilityService visibility;

    public String apiKeyId() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return null;
        }
        Object v = attrs.getAttribute(SecurityConfig.ATTR_API_KEY_ID, RequestAttributes.SCOPE_REQUEST);
        return v == null ? null : String.valueOf(v);
    }

    public void requireScope(String scope) {
        apiKeyService.requireScope(apiKeyId(), scope);
    }

    public boolean isAdmin() {
        return roleService.isAdminAny(RequestUser.roles());
    }

    private ResourceVisibilityService.Principal principal() {
        return new ResourceVisibilityService.Principal(
                RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
    }

    public boolean canReadKb(Integer builtin, String createdBy) {
        return visibility.canReadKbManagement(principal(), builtin, createdBy, isAdmin());
    }

    public boolean canReadKb(KnowledgeBase kb) {
        return canReadKb(kb.getBuiltin(), kb.getCreatedBy());
    }

    public boolean canManageKb(KnowledgeBase kb) {
        return visibility.canManage(principal(), kb.getCreatedBy());
    }

    public boolean canReadDoc(AiDocument doc) {
        return visibility.canRead(principal(), doc.getCreatedBy());
    }
}
