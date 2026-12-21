package com.wenqu.ai.service.market;

import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.UserMcpMapper;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.util.McpServerRules;
import lombok.RequiredArgsConstructor;

import java.util.List;
import java.util.UUID;
import com.wenqu.ai.service.mcp.McpClientService;
import com.wenqu.ai.service.ops.AuditService;

/**
 * MCP 目录安装：落安装人自己的 {@code c_ai_user_mcp}（安装即复制）并后台连接。
 * 从 {@link MarketService} 拆出，重名/超限走既有失败语义。
 */
@RequiredArgsConstructor
class MarketMcpInstallService {

    private final UserMcpMapper userMcpMapper;
    private final McpClientService mcpClientService;
    private final MarketPayloadStore payloadStore;
    private final AuditService audit;

    /** MCP 目录安装：落安装人自己的 {@code c_ai_user_mcp}（安装即复制）并后台连接；重名/超限走既有失败语义。 */
    UserMcp installMcp(String uid, MarketItem item) {
        JSONObject payload = payloadStore.payloadJson(item);
        String name = MarketCodecs.str(payload, "name");
        String url = MarketCodecs.str(payload, "url");
        McpServerRules.validate(name, url);
        List<UserMcp> mine = userMcpMapper.selectList(
                new LambdaQueryWrapper<UserMcp>().eq(UserMcp::getUid, uid));
        // 同名先判（优先级高于配额）：同名同址=已装过，同名不同址=不静默改写用户自己的配置
        for (UserMcp row : mine) {
            if (name.equals(row.getName())) {
                if (url.equals(row.getUrl())) {
                    throw new BizException("该服务已在你的 MCP 列表里（同名同址），无需重复安装");
                }
                throw new BizException("已存在同名 MCP 服务（" + name + "）；目录不会覆盖你的配置，"
                        + "请到「MCP 外部工具」改名或删除后再安装");
            }
        }
        if (mine.size() >= McpServerRules.MAX_SERVERS_PER_USER) {
            throw new BizException("已达上限（每人最多 " + McpServerRules.MAX_SERVERS_PER_USER + " 个 MCP 服务）");
        }
        UserMcp row = new UserMcp();
        row.setId(UUID.randomUUID().toString());
        row.setUid(uid);
        row.setScope(UserMcp.SCOPE_PERSONAL);
        row.setName(name);
        row.setUrl(url);
        row.setType(McpServerRules.normalizeType(MarketCodecs.str(payload, "type")));
        row.setEnabled(1);
        userMcpMapper.insert(row);
        mcpClientService.refresh(uid); // 增量对齐：只连这一个新服务，其余连接不动
        audit.record("[AUDIT] 市场 MCP 安装 uid={} item={} key={} mcpId={}", uid, item.getId(), name, row.getId());
        return row;
    }
}
