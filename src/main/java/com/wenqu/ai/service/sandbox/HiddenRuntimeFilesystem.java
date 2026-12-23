package com.wenqu.ai.service.sandbox;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.local.LocalFilesystem;
import io.agentscope.harness.agent.filesystem.model.FileInfo;
import io.agentscope.harness.agent.filesystem.model.GlobResult;
import io.agentscope.harness.agent.filesystem.model.GrepMatch;
import io.agentscope.harness.agent.filesystem.model.GrepResult;
import io.agentscope.harness.agent.filesystem.model.LsResult;

/**
 * 聊天档 scratch 文件系统：在列目录/搜索类结果里隐藏框架运行时目录 {@code .agentscope-runtime}。
 * <p>运行时目录是会话日志/检查点的宿主，读写本身由框架守卫拒绝（Session journal is reserved for the runtime），
 * 但列目录/glob/grep 仍会把它露给模型、诱使模型试探。这里只在「模型可见的结果」上过滤，不动读写与
 * sessionStorage（框架自己能正常写日志）。
 *
 * @author yuanke
 */
class HiddenRuntimeFilesystem extends LocalFilesystem {

    static final String RUNTIME_DIR = ".agentscope-runtime";

    HiddenRuntimeFilesystem(Path root, boolean sandboxed, int maxFileSizeMb) {
        super(root, sandboxed, maxFileSizeMb);
    }

    @Override
    public LsResult ls(RuntimeContext runtimeContext, String path) {
        LsResult result = super.ls(runtimeContext, path);
        if (result == null || !result.isSuccess() || result.entries() == null) {
            return result;
        }
        List<FileInfo> kept = new ArrayList<>();
        for (FileInfo info : result.entries()) {
            if (info != null && !isRuntimePath(info.path())) {
                kept.add(info);
            }
        }
        return LsResult.success(kept);
    }

    @Override
    public GlobResult glob(RuntimeContext runtimeContext, String pattern, String path) {
        GlobResult result = super.glob(runtimeContext, pattern, path);
        if (result == null || !result.isSuccess() || result.matches() == null) {
            return result;
        }
        List<FileInfo> kept = new ArrayList<>();
        for (FileInfo info : result.matches()) {
            if (info != null && !isRuntimePath(info.path())) {
                kept.add(info);
            }
        }
        return GlobResult.success(kept);
    }

    @Override
    public GrepResult grep(RuntimeContext runtimeContext, String pattern, String path, String glob) {
        GrepResult result = super.grep(runtimeContext, pattern, path, glob);
        if (result == null || !result.isSuccess() || result.matches() == null) {
            return result;
        }
        List<GrepMatch> kept = new ArrayList<>();
        for (GrepMatch match : result.matches()) {
            if (match != null && !isRuntimePath(match.path())) {
                kept.add(match);
            }
        }
        return GrepResult.success(kept);
    }

    /** 路径任一段为 .agentscope-runtime 即视为运行时路径（兼容前导/尾随斜杠）。 */
    static boolean isRuntimePath(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        String p = raw.trim().replace('\\', '/');
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        for (String seg : p.split("/")) {
            if (RUNTIME_DIR.equals(seg)) {
                return true;
            }
        }
        return false;
    }
}
