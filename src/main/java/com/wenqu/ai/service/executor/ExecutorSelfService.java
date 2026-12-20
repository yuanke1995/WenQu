package com.wenqu.ai.service.executor;

import com.wenqu.ai.executor.ExecutorRegistry;
import com.wenqu.ai.executor.ExecutorService;

import com.wenqu.ai.dto.ExecutorRequest;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 登录态执行器自助：设备清单、目录/SSH 别名浏览、弹目录框、撤销设备。 */
@Service
@RequiredArgsConstructor
public class ExecutorSelfService {
    private final ExecutorService executorService;
    private final ExecutorRegistry registry;

    public Map<String, Object> devices() {
        List<Map<String, Object>> rows = executorService.list(RequestUser.uid());
        rows.forEach(r -> r.put("online", registry.online(String.valueOf(r.get("id")))));
        return ExecutorResponses.ok(rows);
    }

    public Map<String, Object> browse(String executorId, String path) {
        if (!executorService.belongsTo(RequestUser.uid(), executorId)) {
            return ExecutorResponses.fail(403, "这台执行器不属于你");
        }
        if (!registry.online(executorId)) {
            return ExecutorResponses.fail(503, "执行器不在线：先在那台电脑上启动 wenqu-agent 再试");
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("path", path == null ? "" : path);
        ExecutorRegistry.Result r = registry.call(executorId, "list", args, 25_000);
        if (!r.ok()) {
            return ExecutorResponses.fail(502, r.message() == null ? "执行器没有返回" : r.message());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("path", r.data().get("path") == null ? (path == null ? "" : path) : r.data().get("path"));
        data.put("dirs", dirsOf(r));
        return ExecutorResponses.ok(data);
    }

    public Map<String, Object> pickDir(ExecutorRequest body) {
        String executorId = body == null || body.getExecutorId() == null ? "" : body.getExecutorId();
        if (!executorService.belongsTo(RequestUser.uid(), executorId)) {
            return ExecutorResponses.fail(403, "这台执行器不属于你");
        }
        if (!registry.online(executorId)) {
            return ExecutorResponses.fail(503, "执行器不在线：先在那台电脑上启动 wenqu-agent 再试");
        }
        ExecutorRegistry.Result r = registry.call(executorId, "pickDir", new LinkedHashMap<>(), 120_000);
        if (!r.ok()) {
            return ExecutorResponses.fail(502, r.code() + "：" + r.message());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("path", r.data().get("path"));
        return ExecutorResponses.ok(data);
    }

    public Map<String, Object> revoke(String id) {
        executorService.revoke(RequestUser.uid(), id);
        return ExecutorResponses.ok(true);
    }

    public Map<String, Object> sshAliases(String executorId) {
        if (!executorService.belongsTo(RequestUser.uid(), executorId)) {
            return ExecutorResponses.fail(403, "这台执行器不属于你");
        }
        if (!registry.online(executorId)) {
            return ExecutorResponses.fail(503, "执行器不在线：先在那台电脑上启动 wenqu-agent");
        }
        ExecutorRegistry.Result r = registry.call(executorId, "sshAliases", new LinkedHashMap<>(), 15_000);
        if (!r.ok()) {
            return ExecutorResponses.fail(502, r.code() + "：" + r.message());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("aliases", r.data().get("aliases"));
        data.put("configPath", r.data().get("configPath"));
        data.put("exists", r.data().get("exists"));
        return ExecutorResponses.ok(data);
    }

    public Map<String, Object> sshAliasBrowse(String executorId, String alias, String path) {
        if (!executorService.belongsTo(RequestUser.uid(), executorId)) {
            return ExecutorResponses.fail(403, "这台执行器不属于你");
        }
        if (!registry.online(executorId)) {
            return ExecutorResponses.fail(503, "执行器不在线：先在那台电脑上启动 wenqu-agent");
        }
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
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("path", r.data().get("path") == null ? (path == null ? "" : path) : r.data().get("path"));
        data.put("dirs", dirsOf(r));
        return ExecutorResponses.ok(data);
    }

    public Map<String, Object> sshAliasTest(ExecutorRequest body) {
        String executorId = body == null || body.getExecutorId() == null ? "" : body.getExecutorId();
        String alias = body == null || body.getAlias() == null ? "" : body.getAlias();
        if (!executorService.belongsTo(RequestUser.uid(), executorId)) {
            return ExecutorResponses.fail(403, "这台执行器不属于你");
        }
        if (!registry.online(executorId)) {
            return ExecutorResponses.fail(503, "执行器不在线：先在那台电脑上启动 wenqu-agent");
        }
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
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("output", r.data().get("output"));
        data.put("exitCode", r.data().get("exitCode"));
        return ExecutorResponses.ok(data);
    }

    private static List<Map<String, Object>> dirsOf(ExecutorRegistry.Result r) {
        List<Map<String, Object>> dirs = new ArrayList<>();
        Object raw = r.data().get("entries");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> m) || !Boolean.TRUE.equals(m.get("isDir"))) {
                    continue;
                }
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("path", m.get("path"));
                d.put("name", m.get("name"));
                dirs.add(d);
            }
        }
        return dirs;
    }
}
