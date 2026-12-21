package com.wenqu.ai.service.market;

import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.mapper.MarketInstallLogMapper;
import com.wenqu.ai.mapper.MarketInstallMapper;
import com.wenqu.ai.mapper.MarketItemMapper;
import com.wenqu.ai.mapper.MarketVersionMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.UserMcpMapper;
import com.wenqu.ai.skill.UserSkillStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.mcp.McpClientService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.org.RoleService;
import com.wenqu.ai.service.user.UserRoleService;
import com.wenqu.ai.service.workflow.WorkflowService;

/**
 * 市场服务的依赖聚合：17 个既有协作者集中由本组件承载，再分批装配给市场的读写/安装/统计等子协作者。
 * 这样 {@link MarketService} 门面只持有子协作者引用，保持外层耦合在阈值内。
 */
@Component
@RequiredArgsConstructor
public class MarketDeps {

    final MarketItemMapper itemMapper;
    final MarketInstallMapper installMapper;
    final MarketVersionMapper versionMapper;
    final MarketInstallLogMapper installLogMapper;
    final UserSkillStore skillStore;
    final UserMapper userMapper;
    final RoleService roleService;
    final AgentService agentService;
    final WorkflowService workflowService;
    final KnowledgeBaseMapper kbMapper;
    final UserMcpMapper userMcpMapper;
    final McpClientService mcpClientService;
    final ResourceVisibilityService visibility;
    final UserRoleService userRoleService;
    final MarketPayloadStore payloadStore;
    final AuditService audit;
    final PlatformTransactionManager txManager;

    /**
     * 旧版 {@link MarketService} 构造签名（17 参与方）→ {@link MarketDeps} 的装配适配器，
     * 仅用于保留测试直接构造的兼容入口；Spring 注入路径不经过本方法。
     */
    /** 旧构造签名的参数包（17 个历史参与方按原顺序传入）。 */
    record LegacyArgs(Object itemMapper, Object installMapper, Object versionMapper,
                      Object installLogMapper, Object skillStore, Object userMapper,
                      Object roleService, Object agentService, Object workflowService,
                      Object kbMapper, Object userMcpMapper, Object mcpClientService,
                      Object visibility, Object userRoleService, Object payloadStore,
                      Object audit, Object txManager) {
    }

    /** 装配供应商/模型的前端视图拼装器（构造由依赖聚合类承担，门面不直接耦合该类型）。 */
    MarketViewAssembler newViewAssembler() {
        return new MarketViewAssembler(userMapper, userMcpMapper, payloadStore);
    }

    static MarketDeps of(LegacyArgs args) {
        return new MarketDeps(
                (MarketItemMapper) args.itemMapper(),
                (MarketInstallMapper) args.installMapper(),
                (MarketVersionMapper) args.versionMapper(),
                (MarketInstallLogMapper) args.installLogMapper(),
                (UserSkillStore) args.skillStore(),
                (UserMapper) args.userMapper(),
                (RoleService) args.roleService(),
                (AgentService) args.agentService(),
                (WorkflowService) args.workflowService(),
                (KnowledgeBaseMapper) args.kbMapper(),
                (UserMcpMapper) args.userMcpMapper(),
                (McpClientService) args.mcpClientService(),
                (ResourceVisibilityService) args.visibility(),
                (UserRoleService) args.userRoleService(),
                (MarketPayloadStore) args.payloadStore(),
                (AuditService) args.audit(),
                (PlatformTransactionManager) args.txManager());
    }
}
