package com.wenqu.ai.service.executor;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.wenqu.ai.executor.ExecutorRegistry;
import com.wenqu.ai.executor.ExecutorService;
import com.wenqu.ai.dto.ExecutorRequest;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.protocol.ExecutorBrowseVo;
import com.wenqu.ai.vo.protocol.ExecutorDeviceVo;
import com.wenqu.ai.vo.protocol.ExecutorDirVo;
import com.wenqu.ai.vo.protocol.ExecutorEnvelopeVo;
import com.wenqu.ai.vo.protocol.ExecutorPickDirVo;
import com.wenqu.ai.vo.protocol.ExecutorSshAliasesVo;
import com.wenqu.ai.vo.protocol.ExecutorSshAliasTestVo;
import lombok.RequiredArgsConstructor;

/** 登录态执行器自助：设备清单、目录/SSH 别名浏览、弹目录框、撤销设备。 */
@Service
@RequiredArgsConstructor
public class ExecutorSelfService {
    private final ExecutorService executorService;
    private final ExecutorRegistry registry;

    public ExecutorEnvelopeVo devices() {
        List<ExecutorDeviceVo> rows = new ArrayList<>();
        for (Map<String, Object> r : executorService.list(RequestUser.uid())) {
            Object id = r.get("id");
            rows.add(new ExecutorDeviceVo(id, r.get("name"), r.get("os"), r.get("last_seen"),
                    r.get("revoked"), registry.online(String.valueOf(id))));
        }
        return ExecutorResponses.ok(rows);
    }

    public ExecutorEnvelopeVo browse(String executorId, String path) {
        ExecutorEnvelopeVo denied = checkOnline(executorId, "执行器不在线：先在那台电脑上启动 wenqu-agent 再试");
        if (denied != null){ return denied; }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("path", path == null ? "" : path);
        ExecutorRegistry.Result r = registry.call(executorId, "list", args, 25_000);
        if (!r.ok()) {
            return ExecutorResponses.fail(502, r.message() == null ? "执行器没有返回" : r.message());
        }
        Object resolved = r.data().get("path") == null ? (path == null ? "" : path) : r.data().get("path");
        return ExecutorResponses.ok(new ExecutorBrowseVo(resolved, dirsOf(r)));
    }

    public ExecutorEnvelopeVo pickDir(ExecutorRequest body) {
        String executorId = body == null || body.getExecutorId() == null ? "" : body.getExecutorId();
        ExecutorEnvelopeVo denied = checkOnline(executorId, "执行器不在线：先在那台电脑上启动 wenqu-agent 再试");
        if (denied != null){ return denied; }
        ExecutorRegistry.Result r = registry.call(executorId, "pickDir", new LinkedHashMap<>(), 120_000);
        if (!r.ok()) {
            return ExecutorResponses.fail(502, r.code() + "：" + r.message());
        }
        return ExecutorResponses.ok(new ExecutorPickDirVo(r.data().get("path")));
    }

    public ExecutorEnvelopeVo revoke(String id) {
        executorService.revoke(RequestUser.uid(), id);
        return ExecutorResponses.ok(true);
    }

    public ExecutorEnvelopeVo sshAliases(String executorId) {
        ExecutorEnvelopeVo denied = checkOnline(executorId, "执行器不在线：先在那台电脑上启动 wenqu-agent");
        if (denied != null){ return denied; }
        ExecutorRegistry.Result r = registry.call(executorId, "sshAliases", new LinkedHashMap<>(), 15_000);
        if (!r.ok()) {
            return ExecutorResponses.fail(502, r.code() + "：" + r.message());
        }
        return ExecutorResponses.ok(new ExecutorSshAliasesVo(r.data().get("aliases"),
                r.data().get("configPath"), r.data().get("exists")));
    }

    public ExecutorEnvelopeVo sshAliasBrowse(String executorId, String alias, String path) {
        ExecutorEnvelopeVo denied = checkOnline(executorId, "执行器不在线：先在那台电脑上启动 wenqu-agent");
        if (denied != null){ return denied; }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("path", path == null ? "" : path);
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("alias", alias);
        wrapper.put("op", "list");
        wrapper.put("args", args);
        ExecutorRegistry.Result r = registry.call(executorId, "ssh", wrapper, 30_000);
        if (!r.ok()) {
            return ExecutorResponses.fail(502, r.code() + "：" + r.message());
        }
        Object resolved = r.data().get("path") == null ? (path == null ? "" : path) : r.data().get("path");
        return ExecutorResponses.ok(new ExecutorBrowseVo(resolved, dirsOf(r)));
    }

    public ExecutorEnvelopeVo sshAliasTest(ExecutorRequest body) {
        String executorId = body == null || body.getExecutorId() == null ? "" : body.getExecutorId();
        String alias = body == null || body.getAlias() == null ? "" : body.getAlias();
        ExecutorEnvelopeVo denied = checkOnline(executorId, "执行器不在线：先在那台电脑上启动 wenqu-agent");
        if (denied != null){ return denied; }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("command", "printf '%s\\n' \"$USER@$HOSTNAME\"; uname -s; pwd");
        args.put("timeoutSeconds", 10);
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("alias", alias);
        wrapper.put("op", "exec");
        wrapper.put("args", args);
        ExecutorRegistry.Result r = registry.call(executorId, "ssh", wrapper, 20_000);
        if (!r.ok()) {
            return ExecutorResponses.fail(502, r.code() + "：" + r.message());
        }
        return ExecutorResponses.ok(new ExecutorSshAliasTestVo(r.data().get("output"),
                r.data().get("exitCode")));
    }

    /** 归属与在线校验共用：不通过返回失败信封，通过返回 null。 */
    private ExecutorEnvelopeVo checkOnline(String executorId, String offlineMsg) {
        if (!executorService.belongsTo(RequestUser.uid(), executorId)) {
            return ExecutorResponses.fail(403, "这台执行器不属于你");
        }
        if (!registry.online(executorId)) {
            return ExecutorResponses.fail(503, offlineMsg);
        }
        return null;
    }

    private static List<ExecutorDirVo> dirsOf(ExecutorRegistry.Result r) {
        List<ExecutorDirVo> dirs = new ArrayList<>();
        Object raw = r.data().get("entries");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> m) || !Boolean.TRUE.equals(m.get("isDir"))) {
                    continue;
                }
                dirs.add(new ExecutorDirVo(m.get("path"), m.get("name")));
            }
        }
        return dirs;
    }
}
