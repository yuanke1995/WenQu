package com.wenqu.ai.startup;

import com.wenqu.ai.service.market.MarketOfficialSeeder;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** 内置技能改为官方市场条目：启动种子把 classpath:skills 打成确定性 zip 种入市场。 */
class MarketSkillSeederTest {

    @Test
    void seedsPackagedSkillsIntoMarketIdempotently() throws Exception {
        MarketOfficialSeeder market = mock(MarketOfficialSeeder.class);
        MarketSkillSeeder seeder = new MarketSkillSeeder(market);

        seeder.run(new DefaultApplicationArguments());

        org.mockito.ArgumentCaptor<MarketOfficialSeeder.SkillSeed> cap =
                org.mockito.ArgumentCaptor.forClass(MarketOfficialSeeder.SkillSeed.class);
        verify(market, times(3)).seedOfficialSkill(cap.capture());
        assertThat(cap.getAllValues())
                .extracting(MarketOfficialSeeder.SkillSeed::key,
                        MarketOfficialSeeder.SkillSeed::name, MarketOfficialSeeder.SkillSeed::version)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("step-by-step-answering", "操作步骤回答规范", "1.0.0"),
                        org.assertj.core.groups.Tuple.tuple("multi-source-crosscheck", "多来源交叉核对", "1.0.0"),
                        org.assertj.core.groups.Tuple.tuple("web-search-usage", "联网搜索使用规范", "1.0.0"));
        assertThat(cap.getAllValues()).allSatisfy(seed -> {
            assertThat(seed.summary()).isNotBlank();
            assertThat(seed.description()).isNotBlank();
            assertThat(seed.zipBytes()).isNotEmpty();
        });
    }

    @Test
    void zipBytesAreDeterministicAndContainSkillMd() throws Exception {
        byte[] a = MarketSkillSeeder.zipBytes("demo", new java.util.TreeMap<>(java.util.Map.of(
                "SKILL.md", "---\nname: demo\ndescription: d\n---\nbody\n".getBytes(StandardCharsets.UTF_8))));
        byte[] b = MarketSkillSeeder.zipBytes("demo", new java.util.TreeMap<>(java.util.Map.of(
                "SKILL.md", "---\nname: demo\ndescription: d\n---\nbody\n".getBytes(StandardCharsets.UTF_8))));
        assertThat(a).isEqualTo(b);
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(a), StandardCharsets.UTF_8)) {
            ZipEntry e = zis.getNextEntry();
            assertThat(e).isNotNull();
            assertThat(e.getName()).isEqualTo("demo/SKILL.md");
        }
    }
}
