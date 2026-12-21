package com.wenqu.ai.skill;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.mockito.Mockito.mock;
import com.wenqu.ai.service.sandbox.SandboxService;
import io.agentscope.core.agent.RuntimeContext;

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
        var repo = new WenquSkillRepository(mock(SandboxService.class), store);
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

    @Test
    @DisplayName("带大写字母的技能名按大小写不敏感解析（SkillRef 转小写，frontmatter 原样）")
    void mixedCaseNameResolves() throws Exception {
        Path users = root.resolve("users");
        writeSkill(users.resolve("u1").resolve("API文档规范"), "API 文档规范正文", "API文档规范");

        var store = new UserSkillStore(users.toString(), null);
        var repo = new WenquSkillRepository(mock(SandboxService.class), store);
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();

        var bare = repo.resolveRef(ctx, null, "API文档规范");
        assertThat(bare).isNotNull();
        assertThat(bare.source()).isEqualTo(WenquSkillRepository.SOURCE_USER);
        assertThat(bare.skill().getSkillContent()).contains("API 文档规范正文");

        var userRef = repo.resolveRef(ctx, null, "user:u1:API文档规范");
        assertThat(userRef).isNotNull();
        assertThat(userRef.skill().getSkillContent()).contains("API 文档规范正文");
    }

    private static void writeSkill(Path dir, String body) throws Exception {
        writeSkill(dir, body, "review");
    }

    private static void writeSkill(Path dir, String body, String name) throws Exception {
        Files.createDirectories(dir);
        String md = "---\nname: " + name + "\ndescription: test skill\n---\n\n" + body + "\n";
        Files.writeString(dir.resolve("SKILL.md"), md, StandardCharsets.UTF_8);
    }
}
