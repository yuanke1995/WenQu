package com.wenqu.ai.service.agents;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AgentBindingMapper;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.AgentBinding;
import com.wenqu.ai.service.httptool.HttpToolService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 智能体写路径：新建、更新、删除、设默认及身份字段守卫。
 *
 * <p>从 {@link AgentService} 拆出；读写分离后本类只负责落库与校验，查询门面由 AgentService 承担。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentWriteService {

    private static final String BUILTIN_ICON = AgentService.BUILTIN_ICON;

    private final AgentMapper mapper;
    private final AgentBindingMapper bindingMapper;
    private final AgentBindingService agentBindingService;
    private final AgentFieldMapper fieldMapper;
    private final AgentVersionFacade versionFacade;
    private final HttpToolService httpToolService;
    private final AgentAccessGuard accessGuard;

    /** 新建智能体；isDefault=true 时先清空其它默认 */
    public Agent create(Map<String, Object> body) {
        Agent a = toEntity(body, new Agent());
        // 内置标记不可经 API 产生（toEntity 本就不映射；这里再兜一道，保证「问渠」全局唯一只能由启动维护路径产生）
        a.setIsBuiltin(null);
        // 停用是存量智能体的生命周期动作，新建一律为启用：避免「导入/复制配置」把停用标记带进新行
        a.setDisabled(0);
        a.setCreatedBy(RequestUser.uid());
        a.setCreateTime(LocalDateTime.now());
        a.setUpdateTime(LocalDateTime.now());
        // 子智能体不参与「默认」：它只能被主智能体委派调用，不能作为对话页预选角色
        boolean isSub = Integer.valueOf(1).equals(a.getIsSubagent());
        if (!isSub && (Boolean.TRUE.equals(a.getIsDefault()) || Integer.valueOf(1).equals(a.getIsDefault()))) {
            clearDefault(null); // 新行尚未落库，无自身可排除
            a.setIsDefault(1);
        } else {
            a.setIsDefault(0);
        }
        mapper.insert(a);
        // 能力列已退役（V42）：能力只写绑定表
        agentBindingService.syncFromAgent(a);
        versionFacade.snapshot(a, "创建");
        maskHttpTools(a);
        log.info("[AGENT] 新建智能体 {}（{}）", a.getId(), a.getName());
        return a;
    }

    /** 更新智能体；isDefault 变化时同步处理唯一默认 */
    public Agent update(String id, Map<String, Object> body) {
        // 平台共享行存在保留租户里：更新与版本快照都要在那个租户上下文里跑，否则 SQL 被本租户谓词挡空
        if (AgentService.isPlatformSharedAgent(id)) {
            if (!RequestUser.superadmin()){ throw new BizException(403, "平台预置智能体仅平台超级管理员可配置"); }
            return com.wenqu.ai.util.TenantContext.as(AgentService.PLATFORM_TENANT, () -> doUpdate(id, body));
        }
        return doUpdate(id, body);
    }

    private Agent doUpdate(String id, Map<String, Object> body) {
        Agent existing = mapper.selectById(id);
        if (existing == null){ throw new BizException(404, "智能体不存在"); }
        accessGuard.ensureManageable(existing);
        // 平台共享行：名称/图标/用途/系统提示词是产品身份（播种器每次启动归一），改动 fail-loud 拒绝，
        // 避免「保存成功、重启又变回去」这种事后才发现的漂移
        validatePlatformSharedIdentity(existing, body);
        // 内置智能体（「问渠」）的名称是产品身份的一部分：请求体里出现 name 且与现值不一致时直接拒绝（fail-loud，
        // 不做静默忽略——静默会让用户以为改成功了，刷新后名称"自己变回去"更困惑）
        validateBuiltinIdentity(existing, body);
        // 能力列已退役（V42）：existing 行上不再有能力的值，先把绑定表灌回来，
        // 否则 toEntity 合并后 a 的能力字段全空，保存会把没提交的能力一并清掉。
        agentBindingService.applyTo(existing);
        // 改动前的快照串先算好：toEntity 会就地改写 existing（合并 body 字段），之后就拿不到原值了
        String beforeJson = versionFacade.snapshotJson(existing);
        Agent a = toEntity(body, existing);
        a.setUpdateTime(LocalDateTime.now());
        // 默认智能体不允许停用：未显式指定 agentId 的会话全走 defaultAgent()，
        // 停掉默认会让所有人静默掉回全局配置——界面上看不出换人了，属于最难排查的那类问题。
        if (AgentService.isDisabled(a) && Integer.valueOf(1).equals(a.getIsDefault())) {
            throw new BizException("「" + existing.getName()
                    + "」是当前默认智能体，不能停用：请先把其它智能体设为默认，再回来停用");
        }
        if (Integer.valueOf(1).equals(a.getIsDefault())) {
            // 本行原本可能已是默认：排除自身，否则 clearDefault 会把它清零而 updateColumns 又不写回该列
            clearDefault(id);
            a.setIsDefault(1);
        }
        // 存量智能体（版本表还空着）首次保存：先把改动前的状态补成 v1，这样本次改动本身也能一键回滚
        // （否则首版即当前态，改砸了没有"上一版"可退）
        if (versionFacade.currentVersionNumber(id) == 0) {
            versionFacade.recordVersion(id, beforeJson, "初始");
        }
        updateColumns(id, body, a);
        // 能力列已退役（V42）：能力只写绑定表。a 上是本次保存后的完整能力视图，
        // 直接以它为权威做全量覆盖，避免「取消某个能力」在绑定表里留下旧行。
        agentBindingService.syncFromAgent(a);
        versionFacade.snapshot(a, "保存");
        maskHttpTools(a);
        log.info("[AGENT] 更新智能体 {}（{}）", a.getId(), a.getName());
        return a;
    }

    private void validatePlatformSharedIdentity(Agent existing, Map<String, Object> body) {
        if (!AgentService.isPlatformSharedAgent(existing) || body == null) {
            return;
        }
        validatePlatformSharedSubagent(existing, body);
        validatePlatformSharedText(existing, body);
        if (body.containsKey("isDefault") && Integer.valueOf(1).equals(toTri(body.get("isDefault")))) {
            throw new BizException("平台预置智能体不能设为全员默认");
        }
    }

    private static void validatePlatformSharedSubagent(Agent existing, Map<String, Object> body) {
        if (body.containsKey("isSubagent") && !Integer.valueOf(1).equals(toTri(body.get("isSubagent")))) {
            throw new BizException("平台预置智能体「" + existing.getName() + "」固定为子智能体（供主智能体委派），用途不可修改");
        }
    }

    private static void validatePlatformSharedText(Agent existing, Map<String, Object> body) {
        validatePlatformSharedName(existing, body);
        validatePlatformSharedIcon(existing, body);
        validatePlatformSharedPrompt(existing, body);
    }

    private static void validatePlatformSharedName(Agent existing, Map<String, Object> body) {
        if (!body.containsKey("name")) {
            return;
        }
        String requested = asText(body.get("name"), 200);
        String normalized = requested == null ? null : requested.trim();
        if (!java.util.Objects.equals(normalized, existing.getName())) {
            throw new BizException("平台预置智能体「" + existing.getName() + "」的名称随产品固定，不可修改");
        }
    }

    private static void validatePlatformSharedIcon(Agent existing, Map<String, Object> body) {
        if (body.containsKey("icon")
            && !java.util.Objects.equals(asText(body.get("icon"), 32), existing.getIcon())) {
            throw new BizException("平台预置智能体「" + existing.getName() + "」的图标随产品固定，不可修改");
        }
    }

    private static void validatePlatformSharedPrompt(Agent existing, Map<String, Object> body) {
        if (body.containsKey("systemPrompt") && !java.util.Objects.equals(
                asText(body.get("systemPrompt"), 60000), asText(existing.getSystemPrompt(), 60000))) {
            throw new BizException("平台预置智能体「" + existing.getName() + "」的系统提示词随产品固定，不可修改");
        }
    }

    private void validateBuiltinIdentity(Agent existing, Map<String, Object> body) {
        if (body != null && body.containsKey("name") && Integer.valueOf(1).equals(existing.getIsBuiltin())) {
            String requested = body.get("name") == null ? null : String.valueOf(body.get("name")).trim();
            if (!existing.getName().equals(requested)) {
                throw new BizException("内置智能体「" + existing.getName() + "」的名称不可修改");
            }
        }
        if (body == null || !Integer.valueOf(1).equals(existing.getIsBuiltin())) {
            return;
        }
        // 同理锁死「用途」与「图标」：内置问渠恒为主智能体（改成子智能体会让它从对话页下拉消失，
        // 全局就没有默认角色了）、图标恒为问渠品牌标。配置页已隐藏这两项，这里做接口层兜底，
        // 防止绕过界面直接调接口改掉身份字段。
        validateBuiltinSubagentAndIcon(existing, body);
        validateBuiltinKbScope(existing, body);
        validateBuiltinPromptAndTools(existing, body);
        validateBuiltinCallback(existing, body);
    }

    private void validateBuiltinSubagentAndIcon(Agent existing, Map<String, Object> body) {
        if (body.containsKey("isSubagent") && Integer.valueOf(1).equals(toTri(body.get("isSubagent")))) {
            throw new BizException("内置智能体「" + existing.getName() + "」固定为主智能体，用途不可修改");
        }
        if (body.containsKey("icon")) {
            String requestedIcon = asText(body.get("icon"), 32);
            if (!BUILTIN_ICON.equals(requestedIcon)) {
                throw new BizException("内置智能体「" + existing.getName() + "」固定使用问渠品牌标，图标不可修改");
            }
        }
    }

    private void validateBuiltinKbScope(Agent existing, Map<String, Object> body) {
        // 知识库范围同为身份锁死项：内置「问渠」固定检索使用者自己的默认库「问渠」＋官方内置手册库——智能体
        // 全局一只、默认库每人一个（运行时按使用者解析，见 ChatService），没有可静态绑定的库 ID。与现值等价的
        // 提交放行（旧前端整单保存不受影响），真正改动 fail-loud 拒绝——静默忽略会让人以为改成功了。
        String curKb = asText(existing.getKnowledgeBaseIds(), 1000);
        String reqKb = body.containsKey("knowledgeBaseIds") ? asText(body.get("knowledgeBaseIds"), 1000) : curKb;
        boolean curOff = Integer.valueOf(1).equals(existing.getKnowledgeDisabled());
        boolean reqOff = body.containsKey("knowledgeDisabled")
                ? Integer.valueOf(1).equals(toTri(body.get("knowledgeDisabled"))) : curOff;
        if (!java.util.Objects.equals(curKb, reqKb) || curOff != reqOff) {
            throw new BizException("内置智能体「" + existing.getName()
                    + "」固定检索默认知识库「问渠」及官方使用手册，知识库范围不可修改");
        }
    }

    private void validateBuiltinPromptAndTools(Agent existing, Map<String, Object> body) {
        // 系统提示词是产品身份；HTTP/工作流工具与轮终回调会把管理员凭据/外部出口挂到全租户共享行，
        // 内置问渠一律随产品固定。与知识库同口径：等价提交放行（整单保存不受影响），真改动 fail-loud。
        if (body.containsKey("systemPrompt")) {
            String curPrompt = asText(existing.getSystemPrompt(), 60000);
            String reqPrompt = asText(body.get("systemPrompt"), 60000);
            if (!java.util.Objects.equals(curPrompt, reqPrompt)) {
                throw new BizException("内置智能体「" + existing.getName() + "」的系统提示词随产品固定，不可修改");
            }
        }
        if ((body.containsKey("toolHttp") && Integer.valueOf(1).equals(toTri(body.get("toolHttp"))))
                || (body.containsKey("httpTools") && AgentCodecs.hasItems(body.get("httpTools")))) {
            throw new BizException("内置智能体「" + existing.getName() + "」不支持 HTTP 工具");
        }
        if ((body.containsKey("toolWorkflow") && Integer.valueOf(1).equals(toTri(body.get("toolWorkflow"))))
                || (body.containsKey("workflowTools") && AgentCodecs.hasItems(body.get("workflowTools")))) {
            throw new BizException("内置智能体「" + existing.getName() + "」不支持工作流工具");
        }
    }

    private static void validateBuiltinCallback(Agent existing, Map<String, Object> body) {
        if (body.containsKey("callbackUrl") && asText(body.get("callbackUrl"), 512) != null) {
            throw new BizException("内置智能体「" + existing.getName() + "」不支持轮终回调");
        }
        if (body.containsKey("callbackSecret")) {
            String s = body.get("callbackSecret") == null ? null : String.valueOf(body.get("callbackSecret"));
            if (s != null && !s.isBlank()) {
                throw new BizException("内置智能体「" + existing.getName() + "」不支持轮终回调");
            }
        }
    }

    /** 出参脱敏：HTTP 工具集的鉴权密文不出服务层（回显只留 hasValue）。 */
    private void maskHttpTools(Agent a) {
        if (a == null || a.getHttpTools() == null){ return; }
        a.setHttpTools(httpToolService.mask(a.getHttpTools()));
    }

    /** 把请求体字段映射到实体（见 {@link AgentFieldMapper#toEntity}）。 */
    private Agent toEntity(Map<String, Object> body, Agent a) {
        return fieldMapper.toEntity(body, a);
    }

    /**
     * 显式 set body 中出现过的字段（见 {@link AgentFieldMapper#updateColumns}）：
     * 不能用 updateById，NOT_NULL 策略会跳过 null 列，「清空/改回跟随」都会静默不生效。
     */
    private void updateColumns(String id, Map<String, Object> body, Agent a) {
        fieldMapper.updateColumns(id, body, a);
    }

    /** 删除智能体（内置标记与平台预置的禁止删除）；主行/版本/绑定三步同事务，不留孤儿 */
    @Transactional(rollbackFor = Exception.class)
    public void delete(String id) {
        // 平台共享行不在本租户里，selectById 查不到——先按固定 id 挡掉，避免落入「删 0 行却报成功」
        if (AgentService.isPlatformSharedAgent(id)) {
            throw new BizException("平台预置智能体不可删除（如需调整请联系平台管理员）");
        }
        Agent existing = mapper.selectById(id);
        if (existing != null) {
            accessGuard.ensureManageable(existing);
            if (Integer.valueOf(1).equals(existing.getIsBuiltin()) || AgentService.isPlatformPreset(existing)) {
                throw new BizException("内置智能体不可删除（如需调整请编辑其配置）");
            }
        }
        mapper.deleteById(id);
        // 版本快照随智能体一并清理（无独立价值，留着只是孤儿数据）
        versionFacade.deleteVersionsByAgent(id);
        bindingMapper.delete(new LambdaQueryWrapper<AgentBinding>()
                .eq(AgentBinding::getAgentId, id));
        log.info("[AGENT] 删除智能体 {}", id);
    }

    /** 设为默认（其余清零） */
    public void setDefault(String id) {
        if (AgentService.isPlatformSharedAgent(id)){ throw new BizException("平台预置智能体不能设为全员默认"); }
        Agent target = mapper.selectById(id);
        if (target == null){ throw new BizException(404, "智能体不存在"); }
        accessGuard.ensureManageable(target);
        if (AgentService.isDisabled(target)) {
            throw new BizException("已停用的智能体不能设为默认：请先启用");
        }
        if (Integer.valueOf(1).equals(target.getIsSubagent())) {
            throw new BizException("子智能体不能设为默认：它只能被主智能体委派调用");
        }
        // 平台预置是能力型助手，不作为全员默认预选：默认助手由管理员在普通助手里显式指定
        if (AgentService.isPlatformPreset(target)) {
            throw new BizException("内置助手「" + target.getName() + "」不能设为全员默认");
        }
        clearDefault(id);
        Agent a = new Agent();
        a.setId(id);
        a.setIsDefault(1);
        a.setUpdateTime(LocalDateTime.now());
        mapper.updateById(a);
        log.info("[AGENT] 设默认智能体 {}", id);
    }

    /**
     * 清掉其它智能体上的默认标记，为把 {@code keepId} 设为默认做准备。
     * <p><b>必须排除 {@code keepId} 本身</b>：本行若原本就是默认，清零后若请求体没带 isDefault，
     * {@link #updateColumns} 不会把该列写回去（只写 body 里出现过的字段）——本行就永久停在 0，
     * 系统默认智能体凭空消失。</p>
     */
    private void clearDefault(String keepId) {
        List<Agent> all = mapper.selectList(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getIsDefault, 1));
        for (Agent a : all) {
            if (a.getId().equals(keepId)){ continue; }
            mapper.update(null, new LambdaUpdateWrapper<Agent>()
                    .eq(Agent::getId, a.getId())
                    .set(Agent::getIsDefault, 0)
                    .set(Agent::getUpdateTime, LocalDateTime.now()));
        }
    }

    /** 文本字段：null/空返回 null；超长截断（空字符串也视为未设置→null，避免存空串干扰"继承"判定） */
    private static String asText(Object v, int max) {
        if (v == null){ return null; }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()){ return null; }
        return s.length() > max ? s.substring(0, max) : s;
    }

    /** 三态解析：true/1 → 1，false/0 → 0，null/其它 → null（继承） */
    private static Integer toTri(Object v) {
        if (v == null){ return null; }
        if (v instanceof Boolean b){ return b ? 1 : 0; }
        if (v instanceof Number n){ return n.intValue() == 0 ? 0 : 1; }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()){ return null; }
        if ("1".equals(s) || "true".equalsIgnoreCase(s)){ return 1; }
        if ("0".equals(s) || "false".equalsIgnoreCase(s)){ return 0; }
        return null;
    }
}
