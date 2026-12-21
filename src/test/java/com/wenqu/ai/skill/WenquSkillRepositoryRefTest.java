package com.wenqu.ai.skill;

import io.agentscope.core.agent.RuntimeContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** 技能来源解析：内置技能已迁到市场，个人目录按 uid/归属精确解析。 */
class WenquSkillRepositoryRefTest {

    @TempDir Path root;

    @Test
    @DisplayName("user:u1:review 只取 u1 的正文，u2 的同名技能不顶替；builtin: 不再解析")
    void userRefPicksOwner() throws Exception {
        Path users = root.resolve("users");
        writeSkill(users.resolve("u1").resolve("review"), "u1 review");
        writeSkill(users.resolve("u2").resolve("review"), "u2 review");

        var store = new UserSkillStore(users.toString(), null);
        var repo = new WenquSkillRepository(mock(com.wenqu.ai.service.SandboxService.class), store);
        RuntimeContext ctx = RuntimeContext.builder().userId("u2").sessionId("s1").build();

        var mine = repo.resolveRef(ctx, null, "user:u2:review");
        assertThat(mine).isNotNull();
        assertThat(mine.skill().getSkillContent()).contains("u2 review");

        // 指定 u1 的技能时，即便当前用户有同名技能也不能顶替
        assertThat(repo.resolveRef(ctx, null, "user:u1:review")).isNull();
        // 内置技能不再常驻个人技能仓库（改为市场安装后的 user 技能）
        assertThat(repo.resolveRef(ctx, null, "builtin:review")).isNull();
        // 历史裸名仍按当前用户优先
        assertThat(repo.resolveRef(ctx, null, "review").skill().getSkillContent()).contains("u2 review");
        // 历史 uid/name 精确解析
        assertThat(repo.resolveRef(ctx, null, "u2/review").skill().getSkillContent()).contains("u2 review");
    }

    private static void writeSkill(Path dir, String body) throws Exception {
        Files.createDirectories(dir);
        String md = "---\nname: review\ndescription: test skill\n---\n\n" + body + "\n";
        Files.writeString(dir.resolve("SKILL.md"), md, StandardCharsets.UTF_8);
    }
}
