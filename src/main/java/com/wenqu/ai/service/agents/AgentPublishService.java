package com.wenqu.ai.service.agents;

import com.wenqu.ai.dto.AgentPublishRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.AgentService;
import com.wenqu.ai.service.AgentShareService;
import com.wenqu.ai.model.AgentShare;
import com.wenqu.ai.service.McpClientService;
import com.wenqu.ai.service.ModelRegistryService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.agent.AgentPublishVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 智能体公开分享：查询发布配置、发布/更新（能力位归一、游客 MCP 名单归属校验、模型可用性校验）、撤销。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class AgentPublishService {

    private final AgentService agentService;
    private final AgentShareService agentShareService;
    private final ModelRegistryService modelRegistryService;
    private final McpClientService mcpClientService;

    public ResultJson<AgentPublishVo> getPublish(String id) {
        ResultJson denied = denyPublishable(id);
        if (denied != null) {
            return denied;
        }
        var share = agentShareService.getByAgent(id);
        if (share == null) {
            return ResultJson.ok(new AgentPublishVo.Summary(false, false, false, false, false,
                    List.of(), null, null));
        }
        return ResultJson.ok(new AgentPublishVo.State(
                share.getEnabled() != null && share.getEnabled() == 1,
                share.getMcpEnabled() != null && share.getMcpEnabled() == 1,
                AgentShareService.guestImagesOn(share),
                AgentShareService.guestFilesOn(share),
                AgentShareService.variablesEnabled(share),
                List.copyOf(AgentShareService.guestMcpServersOf(share)),
                share.getToken() == null ? "" : share.getToken(),
                share.getModelRef() == null ? "" : share.getModelRef(),
                share.getVisitCount() == null ? 0 : share.getVisitCount(),
                share.getLastVisitAt()));
    }

    public ResultJson<AgentPublishVo> publish(String id, AgentPublishRequest body) {
        ResultJson denied = denyPublishable(id);
        if (denied != null) {
            return denied;
        }
        PublishInput in = parseInput(body);
        if (in.enabled() && AgentService.isDisabled(agentService.findReadable(id))) {
            return ResultJson.error("智能体已停用：请先启用，再开启公开分享");
        }
        if (in.mcpEnabled() && !in.enabled()) {
            return ResultJson.error("开启 MCP 端点需要先启用公开分享");
        }
        McpCheck mcp = resolveGuestMcp(in);
        if (mcp.error() != null) {
            return ResultJson.error(mcp.error());
        }
        if (in.enabled() && !in.modelRef().isBlank()) {
            modelRegistryService.assertUsable(in.modelRef(), RequestUser.uid(), RequestUser.role());
        }
        var share = agentShareService.publish(id,
                new AgentShareService.PublishSpec(in.enabled(), in.mcpEnabled(), in.guestImages(),
                        in.guestFiles(), in.modelRef(), mcp.allow(), in.variables()),
                RequestUser.uid());
        return ResultJson.ok(okView(share, in));
    }

    public ResultJson<String> revokePublish(String id) {
        ResultJson denied = denyPublishable(id);
        if (denied != null) {
            return denied;
        }
        agentShareService.revoke(id);
        return ResultJson.ok("已撤销分享");
    }

    private ResultJson<AgentPublishVo> denyPublishable(String id) {
        if (AgentService.isPlatformSharedAgent(id)) {
            return ResultJson.error("平台预置智能体不支持公开发布");
        }
        if (!agentService.manageable(agentService.findReadable(id))) {
            return ResultJson.error("仅可管理自己创建或被授权管理的智能体");
        }
        return null;
    }

    private record PublishInput(boolean enabled, boolean mcpEnabled, boolean guestImages, boolean guestFiles,
                                boolean variables, String modelRef, Set<String> guestMcpServers) {
    }

    private record McpCheck(Set<String> allow, String error) {
    }

    private static PublishInput parseInput(AgentPublishRequest body) {
        boolean enabled = parse(body == null ? null : body.getEnabled());
        boolean mcpEnabled = parse(body == null ? null : body.getMcpEnabled());
        boolean guestImages = parse(body == null ? null : body.getGuestImages());
        boolean guestFiles = parse(body == null ? null : body.getGuestFiles());
        boolean variables = parse(body == null ? null : body.getVariables());
        String modelRef = body == null || body.getModelRef() == null ? "" : String.valueOf(body.getModelRef()).trim();
        Set<String> servers = guestMcpServersOf(body == null ? null : body.getGuestMcpServers());
        if (!enabled) {
            guestImages = false;
            guestFiles = false;
            variables = false;
        }
        return new PublishInput(enabled, mcpEnabled, guestImages, guestFiles, variables, modelRef, servers);
    }

    private McpCheck resolveGuestMcp(PublishInput in) {
        if (!in.enabled() || in.guestMcpServers().isEmpty()) {
            return new McpCheck(Set.of(), null);
        }
        Set<String> mine;
        try {
            mine = mcpClientService.serverNames(RequestUser.uid());
        } catch (Exception ignored) {
            mine = Set.of();
        }
        final Set<String> registered = mine;
        List<String> notMine = in.guestMcpServers().stream()
                .filter(n -> !registered.contains(n)).toList();
        if (!notMine.isEmpty()) {
            return new McpCheck(Set.of(),
                    "游客 MCP 名单里有你未登记或已停用的服务：" + String.join("、", notMine));
        }
        return new McpCheck(in.guestMcpServers(), null);
    }

    private static AgentPublishVo okView(AgentShare share, PublishInput in) {
        return new AgentPublishVo.Summary(
                in.enabled(),
                in.mcpEnabled(),
                AgentShareService.guestImagesOn(share),
                AgentShareService.guestFilesOn(share),
                AgentShareService.variablesEnabled(share),
                List.copyOf(AgentShareService.guestMcpServersOf(share)),
                share.getToken() == null ? "" : share.getToken(),
                share.getModelRef() == null ? "" : share.getModelRef());
    }

    private static Set<String> guestMcpServersOf(List<Object> raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw != null) {
            for (Object o : raw) {
                if (o != null && !String.valueOf(o).isBlank()) {
                    out.add(String.valueOf(o).trim());
                }
            }
        }
        return out;
    }

    private static boolean parse(Object value) {
        return Boolean.parseBoolean(String.valueOf(value));
    }
}
