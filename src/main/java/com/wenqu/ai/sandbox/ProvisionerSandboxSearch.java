package com.wenqu.ai.sandbox;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 沙盒内 grep / glob 检索（从 {@link ProvisionerSandboxBackend} 抽出）。
 */
final class ProvisionerSandboxSearch {

    private ProvisionerSandboxSearch() {
    }

    static ProvisionerSandboxBackend.GrepResult grep(ProvisionerSandboxBackend backend, String pattern,
                                                     String path, String glob, Integer maxCount) {
        String normalized;
        try {
            normalized = ProvisionerSandboxBackend.normalizePath(path == null ? "/" : path);
        } catch (RuntimeException exc) {
            return new ProvisionerSandboxBackend.GrepResult(null, "Invalid path '" + (path == null ? "/" : path)
                + "': " + exc.getMessage(), false);
        }
        List<String> searchPaths = backend.readableSearchPaths(normalized);
        if (searchPaths.isEmpty()) {
            return new ProvisionerSandboxBackend.GrepResult(null,
                    SandboxPathRules.permissionError("read", normalized), false);
        }
        List<ProvisionerSandboxBackend.GrepMatch> matches = new ArrayList<>();
        boolean truncated = false;
        for (String searchPath : searchPaths) {
            Integer remaining = null;
            if (maxCount != null) {
                remaining = Math.max(maxCount - matches.size(), 0);
                if (remaining == 0) {
                    truncated = true;
                    break;
                }
            }
            ProvisionerSandboxBackend.GrepResult part = backend.superGrep(pattern, searchPath, glob, remaining);
            if (part.error() != null) {
                return part;
            }
            matches.addAll(part.matches());
            truncated = truncated || part.truncated();
        }
        if (maxCount != null && matches.size() > maxCount) {
            matches = matches.subList(0, maxCount);
            truncated = true;
        }
        return new ProvisionerSandboxBackend.GrepResult(
                SandboxPathRules.filterReadableMatches(matches, backend::canReadPath), null, truncated);
    }

    /** 进程内 grep 实现（对应 deepagents 基类 grep；能力差异见类注释）。测试可覆写。 */
    static ProvisionerSandboxBackend.GrepResult superGrep(ProvisionerSandboxBackend backend, String pattern,
                                                          String path, String glob, Integer maxCount) {
        SandboxRuntimeClient client = backend.getClient();
        String g = glob != null && !glob.isEmpty() ? glob : "**/*";
        SandboxRuntimeClient.SandboxFindFilesResult fr = client.findFiles(path, g);
        List<String> files = fr.files() == null ? List.of() : fr.files();
        List<ProvisionerSandboxBackend.GrepMatch> matches = new ArrayList<>();
        Pattern p = Pattern.compile(Pattern.quote(pattern));
        int count = 0;
        boolean truncated = false;
        for (String f : files) {
            if (maxCount != null && count >= maxCount) {
                truncated = true;
                break;
            }
            byte[] content;
            try {
                content = ProvisionerSandboxFileEditor.readBinary(backend, f, 0, null);
            } catch (RuntimeException ignore) {
                continue;
            }
            String text;
            try {
                text = new String(content, java.nio.charset.StandardCharsets.UTF_8);
            } catch (RuntimeException ignore) {
                continue;
            }
            String[] lines = text.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (maxCount != null && count >= maxCount) {
                    truncated = true;
                    break;
                }
                if (p.matcher(lines[i]).find()) {
                    matches.add(new ProvisionerSandboxBackend.GrepMatch(f, i + 1, lines[i]));
                    count++;
                }
            }
        }
        return new ProvisionerSandboxBackend.GrepResult(matches, null, truncated);
    }

    static ProvisionerSandboxBackend.GlobResult glob(ProvisionerSandboxBackend backend, String pattern, String path) {
        String normalized;
        try {
            normalized = ProvisionerSandboxBackend.normalizePath(path);
        } catch (RuntimeException exc) {
            return new ProvisionerSandboxBackend.GlobResult(null, "Invalid path '" + path + "': " + exc.getMessage());
        }
        if (SandboxPathRules.containsTraversal(pattern)) {
            return new ProvisionerSandboxBackend.GlobResult(null,
                    "Invalid glob pattern: path traversal is not allowed");
        }
        List<String> searchPaths = backend.readableSearchPaths(normalized);
        if (searchPaths.isEmpty()) {
            return new ProvisionerSandboxBackend.GlobResult(null,
                    SandboxPathRules.permissionError("read", normalized));
        }
        List<ProvisionerSandboxBackend.FsEntry> infos = new ArrayList<>();
        for (String searchPath : searchPaths) {
            SandboxRuntimeClient client = backend.getClient();
            SandboxRuntimeClient.SandboxFindFilesResult result =
                    client.findFiles(searchPath, SandboxPathRules.globForSearchRoot(pattern, searchPath));
            if (result.files() != null) {
                for (String file : result.files()) {
                    infos.add(new ProvisionerSandboxBackend.FsEntry(file, false, null));
                }
            }
        }
        infos = SandboxPathRules.filterReadableInfos(infos, backend::canListPath);
        infos.sort((a, b) -> a.path.compareTo(b.path));
        List<ProvisionerSandboxBackend.GlobMatch> matches = new ArrayList<>();
        for (ProvisionerSandboxBackend.FsEntry e : infos) {
            matches.add(new ProvisionerSandboxBackend.GlobMatch(e.path));
        }
        return new ProvisionerSandboxBackend.GlobResult(matches, null);
    }
}
