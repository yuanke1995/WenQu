package com.wenqu.ai.service.agents;

import org.springframework.stereotype.Component;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService.Principal;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.org.RoleService;
import lombok.RequiredArgsConstructor;

/**
 * 智能体可读/可管判定与请求者身份组装。
 *
 * <p>从 {@link AgentService} 拆出，供读写协作者共用同一套权限口径。</p>
 */
@Component
@RequiredArgsConstructor
public class AgentAccessGuard {

    private final ResourceVisibilityService resourceVisibilityService;
    private final RoleService roleService;

    /** 当前请求者（可见性/可管性判定的输入） */
    private Principal principal() {
        return new Principal(RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
    }

    /**
     * 当前用户是否可读取该智能体。归属口径（谁建归谁）：仅创建者可见；
     * 内置「问渠」是系统默认——给每个人用，所有登录用户可读（配置仍只由管理员级维护）。
     * 平台预置助手同样全员可读（见 {@link AgentService#isPlatformPreset}）。
     */
    public boolean readable(Agent a) {
        if (a != null && Integer.valueOf(1).equals(a.getIsBuiltin())){ return true; }
        if (AgentService.isPlatformPreset(a)){ return true; }
        return resourceVisibilityService.canRead(principal(), a == null ? null : a.getCreatedBy());
    }

    /**
     * 当前用户是否可管理该智能体（可配置/设默认/删除；不可删除者由调用方按 isBuiltin 再拦）。
     * <p><b>与 {@link #readable} 的内置豁免对称</b>：内置「问渠」全员可读，<b>管理员级可配置</b>。
     * 新环境播种的内置行 {@code created_by='system'} 永不等于任何登录 uid，通用判定恒为 NONE——
     * 新环境第一个注册的管理员反而改不了自己的内置智能体，故可管理判定在此收口，
     * 与 {@link #readable} 的产品语义对齐。</p>
     */
    public boolean manageable(Agent a) {
        if (a == null){ return false; }
        // 平台共享单行全平台一份，任何租户管理员改了都会影响别人：配置权只留给平台超级管理员
        if (AgentService.isPlatformSharedAgent(a)){ return RequestUser.superadmin(); }
        if (Integer.valueOf(1).equals(a.getIsBuiltin()) || AgentService.isPlatformPreset(a)) {
            return roleService.isAdminAny(RequestUser.roles());
        }
        return resourceVisibilityService.canManage(principal(), a.getCreatedBy());
    }

    /** 当前用户是否可管理该智能体（出现在管理端点前先过这道闸） */
    public void ensureManageable(Agent a) {
        if (!manageable(a)) {
            throw new BizException(403, "无权管理该智能体");
        }
    }
}
