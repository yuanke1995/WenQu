package com.wenqu.ai.service;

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
    static MarketDeps of(Object itemMapper, Object installMapper, Object versionMapper,
                         Object installLogMapper, Object skillStore, Object userMapper,
                         Object roleService, Object agentService, Object workflowService,
                         Object kbMapper, Object userMcpMapper, Object mcpClientService,
                         Object visibility, Object userRoleService, Object payloadStore,
                         Object audit, Object txManager) {
        return new MarketDeps(
                (MarketItemMapper) itemMapper,
                (MarketInstallMapper) installMapper,
                (MarketVersionMapper) versionMapper,
                (MarketInstallLogMapper) installLogMapper,
                (UserSkillStore) skillStore,
                (UserMapper) userMapper,
                (RoleService) roleService,
                (AgentService) agentService,
                (WorkflowService) workflowService,
                (KnowledgeBaseMapper) kbMapper,
                (UserMcpMapper) userMcpMapper,
                (McpClientService) mcpClientService,
                (ResourceVisibilityService) visibility,
                (UserRoleService) userRoleService,
                (MarketPayloadStore) payloadStore,
                (AuditService) audit,
                (PlatformTransactionManager) txManager);
    }
}
