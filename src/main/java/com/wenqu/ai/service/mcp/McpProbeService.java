package com.wenqu.ai.service.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.wenqu.ai.mapper.UserMcpMapper;
import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.service.config.ConfigCryptoService;
import com.wenqu.ai.util.McpHeaders;
import com.wenqu.ai.vo.mcp.McpProbeToolVo;
import com.wenqu.ai.vo.mcp.McpProbeVo;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * MCP 服务的「先测再存」探测（从 {@link McpClientService} 抽出）。
 *
 * <p>探测连接<b>不落配置、不进该用户的连接池</b>：连上取一次工具清单即关闭。
 * 这样填错地址时不需要「先保存、再回来删」。
 *
 * <p>拆出来的理由：这是一条完全独立的短生命周期链路（建连 → initialize → listTools → 关闭），
 * 与常驻连接池的增量对齐/代次/退避重试没有任何共享状态。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class McpProbeService {

    private final UserMcpMapper userMcp;
    private final ConfigCryptoService cryptoService;

    /** 临时连接测试的参数包：地址、类型、显式请求头与归属/编辑态回显服务。 */
    public record ProbeArgs(String url, String type, String headersJson, boolean headersExplicit,
                            String uid, String serverId) {
    }

    /**
     * 临时连接测试：连上取工具清单即关闭。
     *
     * @param headersJson 本次显式填写的请求头（明文 JSON，已由 Controller 校验）；为空时若给了
     *                    {@code serverId} 则取该服务已保存的凭据——编辑态回显只有键名、拿不到明文，
     *                    不这样「测试连接」会对已存凭据的服务必然失败
     */
    public McpProbeVo probe(ProbeArgs args,
                            java.util.function.BiFunction<String, Map<String, String>, McpSyncClient> connector) {
        String url = args.url();
        if (url == null || url.isBlank()) {
            return new McpProbeVo(false, null, null, "地址为空");
        }
        String t = (args.type() == null || args.type().isBlank()) ? "streamable" : args.type();
        McpSyncClient client = null;
        try {
            client = connector.apply(url.trim(),
                    resolveHeaders(args.headersJson(), args.headersExplicit(), args.uid(), args.serverId()));
            client.initialize();
            List<McpProbeToolVo> tools = new ArrayList<>();
            for (McpSchema.Tool tool : client.listTools().tools()) {
                tools.add(new McpProbeToolVo(tool.name(), McpCodecs.brief(tool.description())));
            }
            return new McpProbeVo(true, tools, tools.size(), null);
        } catch (Exception e) {
            return new McpProbeVo(false, null, null, e.getMessage() == null ? "连接失败" : e.getMessage());
        } finally {
            if (client != null) {
                try {
                    client.closeGracefully();
                } catch (Exception ignore) {
                    // 探测用连接，关闭失败无需处理
                }
            }
        }
    }

    /**
     * 探测用的请求头：显式传了 headers 就以它为准（空对象=明确不带凭据），
     * 没传才回落到本人已保存的服务凭据。
     */
    private Map<String, String> resolveHeaders(String headersJson, boolean headersExplicit,
                                               String uid, String serverId) {
        if (headersExplicit){ return headersJson == null ? Map.of() : McpHeaders.parse(headersJson); }
        if (serverId == null || serverId.isBlank() || uid == null || uid.isBlank()){ return Map.of(); }
        try {
            UserMcp row = userMcp.selectById(serverId);
            if (row == null || !uid.equals(row.getUid())){ return Map.of(); }
            return McpTransports.headersOf(row.getHeaders(), cryptoService);
        } catch (Exception e) {
            return Map.of();
        }
    }
}
