package com.wenqu.ai.startup;

import com.wenqu.ai.service.market.MarketOfficialSeeder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 内置技能种入市场（幂等）：把随包分发的 {@code classpath:skills/**} 打成确定性 zip，
 * 以 {@code item_type=skill、author_uid=system} 的官方条目上架到市场；
 * 不再物化为个人常驻技能目录——用户需要时从市场一键安装到自己的技能目录。
 * <p>同一技能内容变化时由 {@link MarketOfficialSeeder#seedOfficialSkill} 刷新指纹并记版本，
 * 管理员下架过的不会被重新上架。
 *
 * @author yuanke
 */
@Slf4j
@Component
@Order(21)
@RequiredArgsConstructor
public class MarketSkillSeeder implements ApplicationRunner {

    private static final String CLASSPATH_ROOT = "skills";
    /** 固定 zip 条目时间戳，保证同一内容生成相同字节（内容指纹不随启动时间跳动）。 */
    private static final long FIXED_ZIP_TIME = 315532800000L;

    private final MarketOfficialSeeder marketOfficialSeeder;

    @Override
    public void run(ApplicationArguments args) {
        try {
            Map<String, TreeMap<String, byte[]>> skills = loadSkills();
            if (skills.isEmpty()) {
                log.info("[SKILL] 本版未随包分发内置技能（classpath:skills 为空）");
                return;
            }
            for (Map.Entry<String, TreeMap<String, byte[]>> e : skills.entrySet()) {
                try {
                    seedSkill(e.getKey(), e.getValue());
                } catch (Exception ex) {
                    log.warn("[MARKET] 内置技能种入市场失败（不阻塞启动）dir={}: {}", e.getKey(), ex.toString());
                }
            }
        } catch (Exception e) {
            log.warn("[MARKET] 内置技能种入市场失败（不阻塞启动）: {}", e.toString());
        }
    }

    /** classpath:skills/** 按一级目录分组；路径相对技能目录，按字典序保证打包顺序稳定。 */
    private Map<String, TreeMap<String, byte[]>> loadSkills() throws Exception {
        Resource[] resources = new PathMatchingResourcePatternResolver()
                .getResources("classpath*:" + CLASSPATH_ROOT + "/**");
        Map<String, TreeMap<String, byte[]>> skills = new TreeMap<>();
        for (Resource r : resources) {
            if (!r.isReadable()){ continue; }
            String url = r.getURL().toString();
            if (url.endsWith("/")){ continue; }
            String relative = relativeOf(url);
            if (relative == null || relative.isBlank()){ continue; }
            int slash = relative.indexOf('/');
            if (slash <= 0 || slash >= relative.length() - 1){ continue; }
            String dir = relative.substring(0, slash);
            String file = relative.substring(slash + 1);
            try (InputStream in = r.getInputStream()) {
                skills.computeIfAbsent(dir, k -> new TreeMap<>()).put(file, in.readAllBytes());
            }
        }
        return skills;
    }

    private void seedSkill(String dir, TreeMap<String, byte[]> files) throws IOException {
        byte[] skillMd = files.get("SKILL.md");
        if (skillMd == null || skillMd.length == 0) {
            log.warn("[MARKET] 跳过缺少 SKILL.md 的内置技能 dir={}", dir);
            return;
        }
        Map<String, Object> fm = frontmatter(new String(skillMd, StandardCharsets.UTF_8));
        String name = str(fm.get("name"));
        String description = str(fm.get("description"));
        String version = str(fm.get("version"));
        if (name.isEmpty() || description.isEmpty()) {
            log.warn("[MARKET] 跳过缺少 name/description 的内置技能 dir={}", dir);
            return;
        }
        byte[] zip = zipBytes(dir, files);
        marketOfficialSeeder.seedOfficialSkill(new MarketOfficialSeeder.SkillSeed(dir, name, description,
                description, version.isEmpty() ? "1" : version, zip));
    }

    /** SKILL.md frontmatter（与 SkillMarkdown 同口径的宽松解析：只读 name/description/version）。 */
    private static Map<String, Object> frontmatter(String text) {
        if (!text.startsWith("---")){ return Map.of(); }
        int firstNl = text.indexOf('\n');
        if (firstNl <= 0){ return Map.of(); }
        int end = text.indexOf("\n---", firstNl);
        if (end <= 0){ return Map.of(); }
        try {
            Object loaded = new Yaml(new SafeConstructor(new LoaderOptions()))
                    .load(text.substring(firstNl + 1, end));
            if (loaded instanceof Map<?, ?> m) {
                Map<String, Object> out = new java.util.LinkedHashMap<>();
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (e.getKey() != null){ out.put(String.valueOf(e.getKey()), e.getValue()); }
                }
                return out;
            }
        } catch (Exception ignored) {
            // 解析失败按无 frontmatter 处理，由调用方告警跳过
        }
        return Map.of();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    /** 确定性 zip：条目按字典序、固定时间戳、STORED 不压缩（字节级稳定，内容指纹不漂移）。 */
    static byte[] zipBytes(String dir, Map<String, byte[]> files) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            for (Map.Entry<String, byte[]> f : new TreeMap<>(files).entrySet()) {
                byte[] content = f.getValue();
                ZipEntry e = new ZipEntry(dir + "/" + f.getKey());
                e.setTime(FIXED_ZIP_TIME);
                e.setMethod(ZipEntry.STORED);
                e.setSize(content.length);
                e.setCompressedSize(content.length);
                CRC32 crc = new CRC32();
                crc.update(content);
                e.setCrc(crc.getValue());
                zos.putNextEntry(e);
                zos.write(content);
                zos.closeEntry();
            }
        }
        return out.toByteArray();
    }

    /** 从资源 URL 里截出 {@code skills/} 之后的相对路径；截不到说明它不属于技能根。 */
    private static String relativeOf(String url) {
        int idx = url.indexOf('/' + CLASSPATH_ROOT + '/');
        if (idx < 0){ return null; }
        return url.substring(idx + CLASSPATH_ROOT.length() + 2);
    }
}
