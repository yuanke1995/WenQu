package com.wenqu.ai.service.mcp;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.UserMcpMapper;
import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.service.config.ConfigCryptoService;
import com.wenqu.ai.util.BatchResults;
import com.wenqu.ai.util.McpHeaders;
import com.wenqu.ai.util.McpServerRules;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.common.BatchFailureVo;
import com.wenqu.ai.vo.common.BatchResultVo;
import com.wenqu.ai.vo.mcp.McpImportVo;
import com.wenqu.ai.vo.mcp.McpImportedItemVo;
import com.wenqu.ai.vo.mcp.McpSkippedItemVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 个人 MCP Server 的写路径业务（从 {@link com.wenqu.ai.controller.McpController} 下沉）：
 * 新增 / 编辑 / 启停 / 删除 / 批量 / 导入，含配额、重名、凭据加解密与写后增量重连。
 *
 * <p>下沉理由：这些是业务规则（上限、重名、平台行写保护、凭据加密），不是 HTTP 适配。
 * Controller 只留 {@code @Permission} 判定与请求解包。可见性/可写性判据（{@link #writable}）
 * 仍需 HttpServletRequest 做管理员级校验，故由 Controller 传布尔结果进来，本类不碰 request。
 *
 * <p>写后连接对齐：个人行刷新本人连接池；平台行不刷（使用者是全员，各人下次取清单时按指纹增量重连）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class McpServerAdminService {

    private static final int MAX_SERVERS = McpServerRules.MAX_SERVERS_PER_USER;
    private static final int MAX_IMPORT = 50;

    private final UserMcpMapper userMcpMapper;
    private final McpClientService mcpClientService;
    private final ConfigCryptoService cryptoService;

    /** 按 id 读一行（不存在返回 null）；可见性/归属判定留在调用方（HTTP 层关注点）。 */
    public UserMcp findById(String id) {
        return id == null ? null : userMcpMapper.selectById(id);
    }

    /** 新增一个 MCP 服务（当前登录用户）。 */
    public UserMcp add(String name, String url, String type, Boolean enabled, Object headersRaw) {
        String uid = RequestUser.uid();
        long count = userMcpMapper.selectCount(new LambdaQueryWrapper<UserMcp>().eq(UserMcp::getUid, uid));
        if (count >= MAX_SERVERS) {
            throw new BizException("最多接入 " + MAX_SERVERS + " 个 MCP 服务");
        }
        name = trim(name);
        url = trim(url);
        McpServerRules.validate(name, url);
        if (userMcpMapper.selectCount(new LambdaQueryWrapper<UserMcp>()
                .eq(UserMcp::getUid, uid).eq(UserMcp::getName, name)) > 0) {
            throw new BizException("已存在同名 MCP 服务（" + name + "）");
        }
        String headers = McpHeaders.normalize(headersRaw);
        UserMcp row = new UserMcp();
        row.setId(UUID.randomUUID().toString());
        row.setUid(uid);
        row.setScope(UserMcp.SCOPE_PERSONAL);
        row.setName(name);
        row.setUrl(url);
        row.setType(McpServerRules.normalizeType(type));
        row.setHeaders(headers == null ? null : cryptoService.encrypt(headers));
        row.setEnabled(enabled == null ? 1 : (Boolean.TRUE.equals(enabled) ? 1 : 0));
        userMcpMapper.insert(row);
        mcpClientService.refresh(uid);
        return row;
    }

    /**
     * 编辑：只改 body 里出现的字段。凭据三种口径——不传=保持原值、传对象=整块替换、
     * clearHeaders=清除、mergeHeaders=逐键合并（值空沿用已存值、removedHeaderKeys 删键）。
     *
     * @param row 已通过可写判据的行（Controller 传入，避免本类依赖 request）
     */
    public UserMcp update(UserMcp row, Map<String, Object> body) {
        if (body.containsKey("name")) {
            String name = trim(text(body, "name"));
            if (!name.equals(row.getName())) {
                boolean dup = userMcpMapper.selectCount(new LambdaQueryWrapper<UserMcp>()
                        .eq(UserMcp::getUid, row.getUid()).eq(UserMcp::getName, name)) > 0;
                if (dup){ throw new BizException("已存在同名 MCP 服务（" + name + "）"); }
            }
            row.setName(name);
        }
        if (body.containsKey("url")){ row.setUrl(trim(text(body, "url"))); }
        if (body.containsKey("type")){ row.setType(McpServerRules.normalizeType(text(body, "type"))); }
        if (body.containsKey("enabled")){ row.setEnabled(Boolean.TRUE.equals(body.get("enabled")) ? 1 : 0); }
        boolean clearHeaders = Boolean.TRUE.equals(body.get("clearHeaders"));
        if (!clearHeaders && Boolean.TRUE.equals(body.get("mergeHeaders"))) {
            // 逐键合并：明文只在这一瞬间存在，合并结果重新整块加密；合并后为空 = 清除
            String merged = McpHeaders.merge(cryptoService.decrypt(row.getHeaders()),
                    body.get("headers"), body.get("removedHeaderKeys"));
            if (merged == null){ clearHeaders = true; }
            else { row.setHeaders(cryptoService.encrypt(merged)); }
        } else if (!clearHeaders && body.containsKey("headers")) {
            String headers = McpHeaders.normalize(body.get("headers"));
            // 「替换为空」与「清除」同义：都要求把可空列显式置 null（updateById 会跳过 null）
            if (headers == null){ clearHeaders = true; }
            else { row.setHeaders(cryptoService.encrypt(headers)); }
        }
        McpServerRules.validate(row.getName(), row.getUrl());
        userMcpMapper.updateById(row);
        if (clearHeaders) {
            // updateById 默认跳过 null（可空列清空不落库）：清除凭据必须显式 set null
            userMcpMapper.update(null, new LambdaUpdateWrapper<UserMcp>()
                    .eq(UserMcp::getId, row.getId())
                    .set(UserMcp::getHeaders, null));
        }
        refreshAfterWrite(row);
        return row;
    }

    /** 启停一个服务（row 已过可写判据）。 */
    public UserMcp setEnabled(UserMcp row, boolean enabled) {
        row.setEnabled(enabled ? 1 : 0);
        userMcpMapper.updateById(row);
        refreshAfterWrite(row);
        return row;
    }

    /** 删除一个服务（row 已过可删除判据）。 */
    public void delete(UserMcp row) {
        userMcpMapper.deleteById(row.getId());
        refreshAfterWrite(row);
    }

    /** 批量启停：逐条按单条口径，部分成功是批量固有语义；改完统一重建本人连接池一次。 */
    public BatchResultVo batchEnabled(List<String> ids, boolean on, WritableResolver resolver) {
        List<String> succeeded = new ArrayList<>();
        List<BatchFailureVo> failed = new ArrayList<>();
        for (String id : ids) {
            try {
                UserMcp row = resolver.writable(id);
                setEnabled(row, on);
                succeeded.add(id);
            } catch (Exception e) {
                failed.add(BatchResults.failItemVo(id, null, BatchResults.errMsg(e)));
            }
        }
        if (!succeeded.isEmpty()){ mcpClientService.refresh(RequestUser.uid()); }
        return BatchResults.resultVo(ids, succeeded, failed);
    }

    /** 批量删除：同批量启停口径。 */
    public BatchResultVo batchDelete(List<String> ids, DeletableResolver resolver) {
        List<String> succeeded = new ArrayList<>();
        List<BatchFailureVo> failed = new ArrayList<>();
        for (String id : ids) {
            try {
                UserMcp row = resolver.deletable(id);
                userMcpMapper.deleteById(row.getId());
                succeeded.add(id);
            } catch (Exception e) {
                failed.add(BatchResults.failItemVo(id, null, BatchResults.errMsg(e)));
            }
        }
        if (!succeeded.isEmpty()){ mcpClientService.refresh(RequestUser.uid()); }
        return BatchResults.resultVo(ids, succeeded, failed);
    }

    /** 批量导入：逐条按单条口径校验（名称/地址/重名/配额），只重连一次。 */
    public McpImportVo importServers(List<?> list) {
        if (list == null || list.isEmpty()){ throw new BizException("没有可导入的服务"); }
        if (list.size() > MAX_IMPORT){ throw new BizException("一次最多导入 " + MAX_IMPORT + " 个服务"); }
        String uid = RequestUser.uid();
        List<UserMcp> existing = userMcpMapper.selectList(
                new LambdaQueryWrapper<UserMcp>().eq(UserMcp::getUid, uid));
        Set<String> names = new HashSet<>();
        for (UserMcp r : existing){ names.add(r.getName()); }
        int remaining = MAX_SERVERS - existing.size();

        List<McpImportedItemVo> added = new ArrayList<>();
        List<McpSkippedItemVo> skipped = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> item)){ continue; }
            String name = trim(text(item, "name"));
            try {
                if (remaining <= 0){ throw new BizException("已达上限（每人最多 " + MAX_SERVERS + " 个服务）"); }
                UserMcp row = importOne(uid, item, names);
                remaining--;
                added.add(new McpImportedItemVo(row.getId(), row.getName()));
            } catch (Exception e) {
                skipped.add(new McpSkippedItemVo(name == null ? "" : name, BatchResults.errMsg(e)));
            }
        }
        if (!added.isEmpty()){ mcpClientService.refresh(uid); }
        return new McpImportVo(added, skipped);
    }

    /** 导入单条：校验 + 建行落库（成功即登记进 names 防后续重名）。 */
    private UserMcp importOne(String uid, Map<?, ?> item, Set<String> names) {
        String name = trim(text(item, "name"));
        String url = trim(text(item, "url"));
        if ((url == null || url.isBlank()) && item.get("command") != null) {
            throw new BizException("平台暂不支持本地进程（stdio）型服务");
        }
        McpServerRules.validate(name, url);
        if (names.contains(name)){ throw new BizException("已存在同名服务"); }
        String headers = McpHeaders.normalize(item.get("headers"));
        UserMcp row = new UserMcp();
        row.setId(UUID.randomUUID().toString());
        row.setUid(uid);
        row.setScope(UserMcp.SCOPE_PERSONAL);
        row.setName(name);
        row.setUrl(url);
        row.setType(McpServerRules.normalizeType(text(item, "type")));
        row.setHeaders(headers == null ? null : cryptoService.encrypt(headers));
        row.setEnabled(1);
        userMcpMapper.insert(row);
        names.add(name);
        return row;
    }

    /**
     * 写完让连接对齐：个人行刷本人；平台行不刷——使用者是全员，逐人刷既做不到也不该做，
     * 每个使用者下一次取清单/问答时按自己池子的指纹增量重连那一个服务。
     */
    private void refreshAfterWrite(UserMcp row) {
        if (UserMcp.SCOPE_PLATFORM.equals(row.getScope())){ return; }
        mcpClientService.refresh(row.getUid());
    }

    private static String text(Map<?, ?> body, String key) {
        Object v = body.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static String trim(String s) {
        return s == null ? null : s.trim();
    }

    /** 可写行解析（Controller 侧做管理员级校验后回填具体行）。 */
    @FunctionalInterface
    public interface WritableResolver {
        UserMcp writable(String id);
    }

    /** 可删除行解析（在可写基础上再挡平台行）。 */
    @FunctionalInterface
    public interface DeletableResolver {
        UserMcp deletable(String id);
    }
}
