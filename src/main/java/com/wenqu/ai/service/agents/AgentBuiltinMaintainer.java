package com.wenqu.ai.service.agents;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.mapper.TenantMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.Tenant;
import com.wenqu.ai.util.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 启动期按租户维护内置「问渠」智能体：多余降级、缺失播种、身份字段归一。
 *
 * <p>从 {@link AgentService} 拆出；保留 {@code ApplicationRunner(@Order(1))} 的启动时序（晚于迁移器）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@Order(1)
public class AgentBuiltinMaintainer implements ApplicationRunner {

    private static final String BUILTIN_NAME = AgentService.BUILTIN_NAME;
    private static final String BUILTIN_ICON = AgentService.BUILTIN_ICON;
    private static final String BUILTIN_SYSTEM_PROMPT = AgentService.BUILTIN_SYSTEM_PROMPT;

    private final AgentMapper mapper;
    private final TenantMapper tenantMapper;

    /**
     * 启动时按租户维护内置「问渠」智能体：多于一个时保留「默认优先、创建最早」的一条，
     * 其余降级为普通智能体（log.warn 留痕）；一个都没有（全新环境/后建租户）时播种最小配置——
     * 各维度全部继承全局，无需任何手工建档。
     * <p><b>为什么必须逐个租户绑定上下文</b>：{@code c_ai_agent} 是行级租户谓词，
     * 未绑定租户时 {@code selectList} 会跨租户摊开（启动任务的既有口径）。不绑定就会看到
     * 别租户已有一条而误判「已存在」，后建租户永远没有默认助手——症状正是这些租户的
     * 用户在对话页下拉里选不到「问渠」。
     * <p>
     * <b>为什么从 @PostConstruct 改成 ApplicationRunner(@Order(1))</b>：本方法会
     * {@code selectList} 整张 {@code c_ai_agent}（MyBatis-Plus 带上实体全部列），
     * 而给该表加列是 {@code SchemaMigrator} 的活——它在 {@code @Order(0)} 的
     * ApplicationRunner 里跑，<b>比 @PostConstruct 晚</b>。列还没补上时这条查询直接
     * SQLSyntaxErrorException（症状：启动日志一行「内置『问渠』维护失败」，且这次启动里
     * 内置智能体的配置没被归一，下次启动才补上）。迁移器是「让后续启动任务能操作新列/新表」
     * 的那一步，本方法就是那个「后续启动任务」。
     */
    @Override
    public void run(ApplicationArguments args) {
        List<String> tenants = new ArrayList<>();
        try {
            for (Tenant t : tenantMapper.selectList(null)){ tenants.add(t.getId()); }
        } catch (Exception e) {
            log.warn("[AGENT] 租户清单读取失败，按 default 维护内置「问渠」: {}", e.getMessage());
        }
        if (tenants.isEmpty()){ tenants.add(TenantContext.DEFAULT_TENANT); }
        for (String tenant : tenants) {
            TenantContext.as(tenant, this::maintainBuiltinAgent);
        }
    }

    public void maintainBuiltinAgent() {
        try {
            List<Agent> builtins = mapper.selectList(new LambdaQueryWrapper<Agent>()
                    .eq(Agent::getIsBuiltin, 1)
                    .orderByDesc(Agent::getIsDefault)
                    .orderByAsc(Agent::getCreateTime)
                    .orderByAsc(Agent::getId));
            if (builtins.size() > 1) {
                Agent keeper = builtins.get(0);
                for (int i = 1; i < builtins.size(); i++) {
                    Agent extra = builtins.get(i);
                    mapper.update(null, new LambdaUpdateWrapper<Agent>()
                            .eq(Agent::getId, extra.getId())
                            .set(Agent::getIsBuiltin, 0)
                            .set(Agent::getUpdateTime, LocalDateTime.now()));
                    log.warn("[AGENT] 内置智能体全局唯一，已将重复行降级为普通智能体: {}（{}）", extra.getName(), extra.getId());
                }
                log.info("[AGENT] 内置「问渠」唯一性维护完成: 保留 {}（{}），降级 {} 条", keeper.getName(), keeper.getId(),
                        builtins.size() - 1);
                return;
            }
            if (builtins.size() == 1) {
                normalizeKeeper(builtins.get(0));
                return;
            }
            seedBuiltin();
        } catch (Exception e) {
            log.warn("[AGENT] 内置「问渠」维护失败（不影响启动，下次启动重试）: {}", e.getMessage());
        }
    }

    private void normalizeKeeper(Agent keeper) {
        LambdaUpdateWrapper<Agent> fix = new LambdaUpdateWrapper<Agent>().eq(Agent::getId, keeper.getId());
        boolean dirty = false;
        // 用途/图标同为身份锁死项（配置页已隐藏、接口层已拒绝改动）：存量环境里若残留历史错值，
        // 在此归一回来——否则库里存着 is_subagent=1 / 非品牌标，界面上已无从纠正
        if (Integer.valueOf(1).equals(keeper.getIsSubagent())) {
            fix.set(Agent::getIsSubagent, 0);
            dirty = true;
            log.warn("[AGENT] 内置「问渠」固定为主智能体，已修正遗留的子智能体标记: {}（{}）", keeper.getName(), keeper.getId());
        }
        if (!BUILTIN_ICON.equals(keeper.getIcon())) {
            fix.set(Agent::getIcon, BUILTIN_ICON);
            dirty = true;
            log.warn("[AGENT] 内置「问渠」固定使用问渠品牌标，已修正遗留图标: {}（{}，原 {}）",
                    keeper.getName(), keeper.getId(), keeper.getIcon());
        }
        // 提示词与外部出口随产品固定：存量环境里若残留历史自定义值，在此归一（接口层已拒绝再次修改）
        if (!BUILTIN_SYSTEM_PROMPT.equals(asText(keeper.getSystemPrompt(), 60000))) {
            fix.set(Agent::getSystemPrompt, BUILTIN_SYSTEM_PROMPT);
            dirty = true;
            log.warn("[AGENT] 内置「问渠」系统提示词随产品固定，已归一: {}（{}）", keeper.getName(), keeper.getId());
        }
        if (AgentCodecs.hasItems(keeper.getHttpTools()) || Integer.valueOf(1).equals(keeper.getToolHttp())) {
            fix.set(Agent::getHttpTools, null);
            fix.set(Agent::getToolHttp, 0);
            dirty = true;
            log.warn("[AGENT] 内置「问渠」不支持 HTTP 工具，已清空: {}（{}）", keeper.getName(), keeper.getId());
        }
        if (AgentCodecs.hasItems(keeper.getWorkflowTools()) || Integer.valueOf(1)
                .equals(keeper.getToolWorkflow())) {
            fix.set(Agent::getWorkflowTools, null);
            fix.set(Agent::getToolWorkflow, 0);
            dirty = true;
            log.warn("[AGENT] 内置「问渠」不支持工作流工具，已清空: {}（{}）", keeper.getName(), keeper.getId());
        }
        if ((keeper.getCallbackUrl() != null && !keeper.getCallbackUrl().isBlank())
                || (keeper.getCallbackSecret() != null && !keeper.getCallbackSecret().isBlank())) {
            fix.set(Agent::getCallbackUrl, null);
            fix.set(Agent::getCallbackSecret, null);
            dirty = true;
            log.warn("[AGENT] 内置「问渠」不支持轮终回调，已清空: {}（{}）", keeper.getName(), keeper.getId());
        }
        if (dirty) {
            fix.set(Agent::getUpdateTime, LocalDateTime.now());
            mapper.update(null, fix);
        }
    }

    private void seedBuiltin() {
        Agent seed = new Agent();
        seed.setName(BUILTIN_NAME);
        seed.setIcon(BUILTIN_ICON);
        seed.setDescription("系统内置，全员可用");
        seed.setIsBuiltin(1);
        seed.setSystemPrompt(BUILTIN_SYSTEM_PROMPT);
        clearDefault(null); // 播种行尚未落库，无自身可排除
        seed.setIsDefault(1);
        seed.setCreatedBy("system");
        LocalDateTime now = LocalDateTime.now();
        seed.setCreateTime(now);
        seed.setUpdateTime(now);
        mapper.insert(seed);
        log.info("[AGENT] 已播种内置「问渠」系统默认智能体: {}（{}）", seed.getId(), seed.getName());
    }

    /** 清掉其它智能体上的默认标记，为把新行设为默认做准备。 */
    private void clearDefault(String keepId) {
        List<Agent> all = mapper.selectList(new LambdaQueryWrapper<Agent>().eq(Agent::getIsDefault, 1));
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
}
