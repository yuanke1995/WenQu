package com.wenqu.ai.skill;

import com.wenqu.ai.common.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * SKILL.md 的<b>格式层</b>：frontmatter 解析、渲染与 YAML 标量转义。
 *
 * <p>从 {@link UserSkillStore} 抽出：那个类把「宿主目录读写」「zip 解包」「URL 安装」
 * 「frontmatter 编解码」四件事混在 1169 行里，而编解码是纯函数、可独立单测，也最常被改
 * （技能格式演进）。
 *
 * <p>错误口径不变：严格模式下 frontmatter 非法/未闭合/缺 description 一律抛 {@link BizException}。
 *
 * @author yuanke
 */
final class SkillMarkdown {

    private static final Logger log = LoggerFactory.getLogger(SkillMarkdown.class);

    /** YAML 裸标量允许的字符（其余一律双引号转义） */
    private static final Pattern YAML_PLAIN = Pattern.compile("[\\p{IsHan}A-Za-z0-9 _.,/()\\-]+");

    private SkillMarkdown() {
    }

    /** 文档模型：frontmatter 里的 name/description/version/category/tags + markdown 正文。 */
    public record Doc(String name, String description, String body, String version,
                       String category, List<String> tags) {
    }

    static Doc readDocFromString(String raw, String fallbackName, boolean strict) {
        String text = stripBom(raw);
        Frontmatter split = splitFrontmatter(text, strict);
        String desc = str(split.fields().get("description"));
        if (split.hasFrontmatter() && strict && desc.isBlank()) {
            throw new BizException("技能缺少 description（frontmatter 里补上：模型靠它判断何时读取）");
        }
        String name = str(split.fields().get("name"));
        if (name.isBlank()) name = fallbackName == null ? "" : fallbackName;
        return new Doc(name, desc, split.body(),
                str(split.fields().get("version")),
                str(split.fields().get("category")),
                parseTags(split.fields().get("tags")));
    }

    /** 一份 SKILL.md 的切分结果：frontmatter 字段表、正文、以及「是否真的带了 frontmatter」。 */
    private record Frontmatter(Map<String, Object> fields, String body, boolean hasFrontmatter) {
    }

    private static String stripBom(String raw) {
        String text = raw == null ? "" : raw;
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    /**
     * 切出 frontmatter 与正文。
     * <p>没有 frontmatter（不以 {@code ---} 开头）时整份都算正文；有开头没结尾、或 YAML 非法，
     * 严格模式下抛 {@link BizException}，宽松模式按「没有 frontmatter」处理并告警——与抽出前一致。
     */
    private static Frontmatter splitFrontmatter(String text, boolean strict) {
        if (!text.startsWith("---")) return new Frontmatter(Map.of(), text, false);
        int firstNl = text.indexOf('\n');
        if (firstNl <= 0) return new Frontmatter(Map.of(), text, false);
        int end = text.indexOf("\n---", firstNl);
        if (end <= 0) {
            if (strict) throw new BizException("frontmatter 未闭合（开头 --- 缺少结束 ---）");
            return new Frontmatter(Map.of(), text, false);
        }
        String yamlText = text.substring(firstNl + 1, end);
        String body = text.substring(skipLineBreaks(text, end + 4));
        try {
            return new Frontmatter(parseYaml(yamlText), body, true);
        } catch (Exception e) {
            if (strict) throw new BizException("frontmatter 不是合法 YAML：" + e.getMessage());
            log.warn("[SKILL] frontmatter 解析失败（按无 frontmatter 处理）: {}", e.getMessage());
            return new Frontmatter(Map.of(), body, false);
        }
    }

    private static int skipLineBreaks(String text, int from) {
        int i = from;
        while (i < text.length() && (text.charAt(i) == '\n' || text.charAt(i) == '\r')) i++;
        return i;
    }

    /** tags 接受 YAML 列表或逗号分隔串（中英文逗号都认），最多 8 个。 */
    private static List<String> parseTags(Object rawTags) {
        List<String> tags = new ArrayList<>();
        if (rawTags instanceof List<?> list) {
            for (Object t : list) {
                String v = str(t);
                if (!v.isEmpty() && tags.size() < 8) tags.add(v);
            }
            return tags;
        }
        if (rawTags == null || String.valueOf(rawTags).isBlank()) return tags;
        for (String t : String.valueOf(rawTags).split("[,，]")) {
            String v = t.trim();
            if (!v.isEmpty() && tags.size() < 8) tags.add(v);
        }
        return tags;
    }

    private static Map<String, Object> parseYaml(String text) {
        Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
        Object loaded = yaml.load(text);
        Map<String, Object> out = new LinkedHashMap<>();
        if (loaded instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (e.getKey() != null) out.put(String.valueOf(e.getKey()), e.getValue());
            }
        }
        return out;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    static String firstLine(String body) {
        if (body == null) return "";
        for (String line : body.split("\\R")) {
            String v = line == null ? "" : line.trim();
            if (v.isEmpty()) continue;
            v = v.replaceFirst("^#{1,6}\\s*", "").replaceFirst("^[-*+]\\s+", "").trim();
            if (v.isEmpty()) continue;
            return v.length() > 120 ? v.substring(0, 120) : v;
        }
        return "";
    }

    static String render(Doc doc) {
        StringBuilder sb = new StringBuilder(64 + doc.body().length());
        sb.append("---\n");
        sb.append("name: ").append(scalar(doc.name())).append('\n');
        sb.append("description: ").append(scalar(doc.description())).append('\n');
        if (doc.version() != null && !doc.version().isBlank()) {
            sb.append("version: ").append(scalar(doc.version())).append('\n');
        }
        if (doc.category() != null && !doc.category().isBlank()) {
            sb.append("category: ").append(scalar(doc.category())).append('\n');
        }
        if (doc.tags() != null && !doc.tags().isEmpty()) {
            sb.append("tags: [");
            for (int i = 0; i < doc.tags().size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(scalar(doc.tags().get(i)));
            }
            sb.append("]\n");
        }
        sb.append("updated: ").append(LocalDate.now().format(DateTimeFormatter.ISO_DATE)).append('\n');
        sb.append("---\n\n");
        sb.append(doc.body() == null ? "" : doc.body().strip()).append('\n');
        return sb.toString();
    }

    /** YAML 标量：安全字符直接裸写，其余双引号转义（description 里常有冒号/引号）。 */
    static String scalar(String s) {
        String v = s == null ? "" : s;
        String lower = v.toLowerCase(Locale.ROOT);
        boolean reserved = Set.of("true", "false", "null", "~", "yes", "no", "on", "off").contains(lower);
        if (!v.isEmpty() && !reserved && YAML_PLAIN.matcher(v).matches()) return v;
        return '"' + v.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "").replace("\n", "\\n") + '"';
    }
}
