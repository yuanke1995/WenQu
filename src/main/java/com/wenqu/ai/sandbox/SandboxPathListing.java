package com.wenqu.ai.sandbox;

import io.agentscope.harness.agent.filesystem.model.FileInfo;
import io.agentscope.harness.agent.filesystem.model.GlobResult;
import io.agentscope.harness.agent.filesystem.model.LsResult;
import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 沙箱目录列举与 glob：走结构化端点并在 Java 侧匹配 basename，带「空结果」负缓存。
 */
@RequiredArgsConstructor
final class SandboxPathListing {

    /** 递归扫描的条目上限：超限宁可报错，也不悄悄给模型一份不完整的清单。 */
    private static final int MAX_GLOB_SCAN_ENTRIES = 5000;

    private final ProvisionerSandboxBackend backend;

    LsResult ls(String target) {
        try {
            List<FileInfo> entries = new ArrayList<>();
            for (SandboxRuntimeClient.SandboxFileEntry entry
                    : backend.getClient().listPath(target, false, true).files()) {
                entries.add(entry.isDirectory()
                        ? FileInfo.ofDir(entry.path(), epochMs(entry.modifiedTime()))
                        : FileInfo.ofFile(entry.path(), sizeOf(entry), epochMs(entry.modifiedTime())));
            }
            return LsResult.success(entries);
        } catch (FileNotFoundError e) {
            return LsResult.fail("路径不存在：" + target);
        } catch (RuntimeException e) {
            // runtime 对「那是文件不是目录」回 HTTP 200 + success:false，
            // 已由客户端在这一层抛出来；这里显式报给模型，不回空目录。
            return LsResult.fail("列目录失败（path=" + target + "）：" + e.getMessage());
        }
    }

    GlobResult glob(String target, String namePattern, SandboxEmptyProbeCache probes) {
        String probeKey = "glob:" + target + "|" + namePattern;
        // 0 命中 / 路径不存在的探测（沙盒技能清单、子智能体声明这类框架固定扫描，多数工作区是空的）
        // 在 TTL 内直接复用上次结果，不再打容器（见 emptyProbeCache 类注释）。
        // 两种「空」分开记：路径不存在必须继续回 fail——上层靠这个区分「目录没建」和「目录为空」。
        if (probes.hit(probeKey + "|nf")) {
            return GlobResult.fail("路径不存在：" + target);
        }
        if (probes.hit(probeKey + "|empty")) {
            return GlobResult.success(List.of());
        }
        Pattern matcher = toBasenameMatcher(namePattern);
        try {
            List<SandboxRuntimeClient.SandboxFileEntry> listed =
                    backend.getClient().listPath(target, true, true).files();
            if (listed.size() > MAX_GLOB_SCAN_ENTRIES) {
                return GlobResult.fail("目录下条目过多（" + listed.size() + " 条，上限 "
                        + MAX_GLOB_SCAN_ENTRIES + " 条），请把路径收窄：" + target);
            }
            List<FileInfo> matches = collectMatches(listed, matcher);
            rememberGlobResult(probes, probeKey, matches);
            matches.sort(Comparator.comparing(FileInfo::path));
            return GlobResult.success(matches);
        } catch (FileNotFoundError e) {
            // 路径不存在不回「0 命中」：那会让上层把「目录没建起来」读成「目录是空的」。
            probes.remember(probeKey + "|nf");
            return GlobResult.fail("路径不存在：" + target);
        } catch (RuntimeException e) {
            return GlobResult.fail("列举失败（path=" + target + "）：" + e.getMessage());
        }
    }

    private static List<FileInfo> collectMatches(List<SandboxRuntimeClient.SandboxFileEntry> listed,
                                                 Pattern matcher) {
        List<FileInfo> matches = new ArrayList<>();
        for (SandboxRuntimeClient.SandboxFileEntry entry : listed) {
            String p = entry.path();
            if (entry.isDirectory() || p == null || p.isEmpty()) {
                continue;
            }
            String name = p.substring(p.lastIndexOf('/') + 1);
            if (matcher.matcher(name).matches()) {
                matches.add(FileInfo.ofFile(p, sizeOf(entry), epochMs(entry.modifiedTime())));
            }
        }
        return matches;
    }

    private static void rememberGlobResult(SandboxEmptyProbeCache probes, String probeKey,
                                           List<FileInfo> matches) {
        if (matches.isEmpty()) {
            probes.remember(probeKey + "|empty");
        } else {
            probes.remove(probeKey + "|empty");
            probes.remove(probeKey + "|nf");
        }
    }

    private static long sizeOf(SandboxRuntimeClient.SandboxFileEntry entry) {
        return entry.size() == null ? 0L : entry.size();
    }

    /** runtime 的 {@code modified_time} 是秒（字符串），FileInfo 要毫秒。 */
    private static long epochMs(String epochSeconds) {
        if (epochSeconds == null || epochSeconds.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(epochSeconds.strip()) * 1000L;
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** glob 模式转 basename 正则：只有 {@code *} 与 {@code ?} 是通配，其余一律按字面。 */
    private static Pattern toBasenameMatcher(String glob) {
        String g = glob == null || glob.isBlank() ? "*" : glob;
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < g.length(); i++) {
            char c = g.charAt(i);
            if (c == '*') {
                regex.append("[^/]*");
            } else if (c == '?') {
                regex.append("[^/]");
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(regex.toString());
    }
}
