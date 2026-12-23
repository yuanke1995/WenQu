package com.wenqu.ai.service.sandbox;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.model.FileInfo;
import io.agentscope.harness.agent.filesystem.model.GlobResult;
import io.agentscope.harness.agent.filesystem.model.GrepResult;
import io.agentscope.harness.agent.filesystem.model.LsResult;
import io.agentscope.harness.agent.filesystem.model.ReadResult;
import io.agentscope.harness.agent.filesystem.model.WriteResult;

/** 聊天档 scratch 隐藏运行时目录：ls/glob/grep 不露 .agentscope-runtime，读写与普通文件不受影响。 */
class HiddenRuntimeFilesystemTest {

    @TempDir
    Path root;

    private static RuntimeContext rt() {
        return RuntimeContext.builder().userId("u1").sessionId("s1").build();
    }

    private void seed() throws Exception {
        Files.writeString(root.resolve("hello.txt"), "hello world\n");
        Files.createDirectories(root.resolve("sub"));
        Files.writeString(root.resolve("sub").resolve("note.txt"), "hello sub\n");
        Files.createDirectories(root.resolve(HiddenRuntimeFilesystem.RUNTIME_DIR).resolve("agents"));
        Files.writeString(root.resolve(HiddenRuntimeFilesystem.RUNTIME_DIR).resolve("secret.txt"), "hello runtime\n");
    }

    private static Set<String> paths(List<FileInfo> infos) {
        return infos.stream().map(FileInfo::path).collect(Collectors.toSet());
    }

    @Test
    @DisplayName("ls：根目录与子目录都不返回 .agentscope-runtime")
    void lsHidesRuntimeDir() throws Exception {
        seed();
        HiddenRuntimeFilesystem fs = new HiddenRuntimeFilesystem(root, true, 64);
        LsResult ls = fs.ls(rt(), ".");
        assertTrue(ls.isSuccess());
        Set<String> names = paths(ls.entries());
        assertTrue(names.stream().anyMatch(p -> p.contains("hello.txt")), names.toString());
        assertFalse(names.stream().anyMatch(HiddenRuntimeFilesystem::isRuntimePath), names.toString());

        // 直接点名运行时目录仍由底层守卫拒绝（不在本包装层改变读写/列表守卫语义）
        assertThrows(SecurityException.class,
                () -> fs.ls(rt(), HiddenRuntimeFilesystem.RUNTIME_DIR));
    }

    @Test
    @DisplayName("glob：匹配结果里不出现运行时目录下的文件")
    void globHidesRuntimeFiles() throws Exception {
        seed();
        HiddenRuntimeFilesystem fs = new HiddenRuntimeFilesystem(root, true, 64);
        GlobResult result = fs.glob(rt(), "**/*.txt", ".");
        assertNotNull(result);
        assertTrue(result.isSuccess());
        Set<String> names = paths(result.matches());
        assertTrue(names.stream().anyMatch(p -> p.contains("hello.txt")), names.toString());
        assertTrue(names.stream().anyMatch(p -> p.contains("note.txt")), names.toString());
        assertFalse(names.stream().anyMatch(HiddenRuntimeFilesystem::isRuntimePath), names.toString());
    }

    @Test
    @DisplayName("grep：运行时目录里的命中被过滤，普通文件命中保留")
    void grepHidesRuntimeMatches() throws Exception {
        seed();
        HiddenRuntimeFilesystem fs = new HiddenRuntimeFilesystem(root, true, 64);
        GrepResult result = fs.grep(rt(), "hello", ".", null);
        assertNotNull(result);
        assertTrue(result.isSuccess());
        List<String> matched = result.matches().stream().map(m -> m.path()).toList();
        assertTrue(matched.stream().anyMatch(p -> p.contains("hello.txt")), matched.toString());
        assertFalse(matched.stream().anyMatch(HiddenRuntimeFilesystem::isRuntimePath), matched.toString());
    }

    @Test
    @DisplayName("读/写与运行时目录写入不受影响（框架仍需写 journal）")
    void readWriteUnaffected() throws Exception {
        seed();
        HiddenRuntimeFilesystem fs = new HiddenRuntimeFilesystem(root, true, 64);
        WriteResult w = fs.write(rt(), "new.txt", "hi");
        assertTrue(w != null && w.isSuccess());
        ReadResult r = fs.read(rt(), "new.txt", 0, 0);
        assertTrue(r != null && r.isSuccess());
        assertTrue(r.fileData().content().contains("hi"));

        assertThrows(SecurityException.class, () -> fs.write(rt(),
                HiddenRuntimeFilesystem.RUNTIME_DIR + "/runtime-note.txt", "runtime ok"));
    }

    @Test
    @DisplayName("isRuntimePath：路径归一化判定")
    void runtimePathMatcher() {
        assertTrue(HiddenRuntimeFilesystem.isRuntimePath("/.agentscope-runtime/"));
        assertTrue(HiddenRuntimeFilesystem.isRuntimePath(".agentscope-runtime\\agents\\a.json"));
        assertTrue(HiddenRuntimeFilesystem.isRuntimePath("sub/.agentscope-runtime/x"));
        assertFalse(HiddenRuntimeFilesystem.isRuntimePath("hello.txt"));
        assertFalse(HiddenRuntimeFilesystem.isRuntimePath("/memory/MEMORY.md"));
        assertFalse(HiddenRuntimeFilesystem.isRuntimePath(null));
        assertFalse(HiddenRuntimeFilesystem.isRuntimePath(""));
    }
}
