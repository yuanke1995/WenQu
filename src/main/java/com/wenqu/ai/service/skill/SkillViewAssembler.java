package com.wenqu.ai.service.skill;

import com.wenqu.ai.skill.UserSkillStore;
import com.wenqu.ai.skill.WenquSkillRepository;
import com.wenqu.ai.vo.skill.SkillFileVo;
import com.wenqu.ai.vo.skill.SkillRowVo;
import com.wenqu.ai.vo.skill.SkillSummaryVo;
import io.agentscope.core.skill.AgentSkill;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 技能响应装配：行视图、页头统计、文件视图、正文摘录与分类推断（无状态静态方法）。
 *
 * @author yuanke
 */
public final class SkillViewAssembler {

    private SkillViewAssembler() {
    }

    /** 技能列表/详情统一视图（withContent 决定是否带全文；statsMap 为空时统计字段归零）。 */
    public static SkillRowVo view(String uid, WenquSkillRepository.SkillEntry e,
                                  UserSkillStore.InstalledSkill meta, boolean withContent,
                                  Map<String, Map<String, Object>> statsMap) {
        AgentSkill s = e.skill();
        String name = s.getName();
        String source = e.source();
        boolean mine = WenquSkillRepository.SOURCE_USER.equals(source);
        boolean workspace = WenquSkillRepository.SOURCE_WORKSPACE.equals(source);
        Map<String, Object> st = statOf(name, statsMap);
        return new SkillRowVo(
                name,
                meta == null ? name : meta.dirName(),
                refOf(uid, name, source),
                s.getDescription(),
                source,
                e.disabled(),
                !workspace,
                mine,
                mine,
                !workspace,
                meta == null ? bytes(s.getSkillContent()) : meta.size(),
                meta == null ? 0L : meta.updatedAt(),
                meta == null ? resourceCount(s) : meta.fileCount(),
                categoryOf(source, name, meta),
                intOf(st, "reads7d"),
                intOf(st, "reads30d"),
                longOf(st, "lastUsedAt"),
                seriesOf(st),
                bodyExcerpt(s.getSkillContent()),
                withContent ? s.getSkillContent() : null);
    }

    private static Map<String, Object> statOf(String name, Map<String, Map<String, Object>> statsMap) {
        if (statsMap == null){ return Map.of(); }
        Map<String, Object> st = statsMap.get(name);
        if (st == null){ st = statsMap.get(name.toLowerCase(Locale.ROOT)); }
        return st == null ? Map.of() : st;
    }

    private static int intOf(Map<String, Object> st, String key) {
        Object v = st.get(key);
        return v instanceof Number n ? n.intValue() : 0;
    }

    private static long longOf(Map<String, Object> st, String key) {
        Object v = st.get(key);
        return v instanceof Number n ? n.longValue() : 0L;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> seriesOf(Map<String, Object> st) {
        Object v = st.get("series7d");
        return v instanceof List<?> list ? (List<Object>) list : List.of();
    }

    private static String refOf(String uid, String name, String source) {
        if (WenquSkillRepository.SOURCE_USER.equals(source)) {
            return "user:" + uid + ":" + name;
        }
        if (WenquSkillRepository.SOURCE_WORKSPACE.equals(source)) {
            return "workspace:skill-list:" + name;
        }
        return "builtin:" + name;
    }

    /** 页头统计条：总数/生效中/30 天总读取/零调用/缺描述。 */
    public static SkillSummaryVo summarizeRows(List<SkillRowVo> rows) {
        int active = 0;
        int reads30dTotal = 0;
        int zeroCall = 0;
        int missingDesc = 0;
        for (SkillRowVo r : rows) {
            if (!r.disabled()) {
                active++;
                int n = r.reads30d();
                reads30dTotal += n;
                if (n == 0) {
                    zeroCall++;
                }
            }
            if (r.description() == null || r.description().isBlank()) {
                missingDesc++;
            }
        }
        return new SkillSummaryVo(rows.size(), active, reads30dTotal, zeroCall, missingDesc);
    }

    /** 用户技能文件行视图。 */
    public static SkillFileVo fileView(UserSkillStore.SkillFile f) {
        return new SkillFileVo(f.path(), f.size(), f.binary());
    }

    /**
     * 正文首段摘录（列表页短描述补显用）：剥 frontmatter、跳过标题与列表符号，
     * 取第一段有效文字，压成一行、上限 120 字。
     */
    private static String bodyExcerpt(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String line : stripFrontmatter(raw).split("\\R")) {
            String v = line.strip();
            if (v.isEmpty() || v.startsWith("#")) {
                if (sb.length() > 0) {
                    break;
                }
                continue;
            }
            String clean = cleanLine(v);
            if (clean.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(clean);
            if (sb.length() >= 120) {
                break;
            }
        }
        return truncate120(sb.toString());
    }

    private static String stripFrontmatter(String raw) {
        if (!raw.startsWith("---")) {
            return raw;
        }
        int end = raw.indexOf("\n---", 3);
        if (end <= 0) {
            return raw;
        }
        int bodyStart = end + 4;
        while (bodyStart < raw.length()
                && (raw.charAt(bodyStart) == '\n' || raw.charAt(bodyStart) == '\r')) {
            bodyStart++;
        }
        return raw.substring(Math.min(bodyStart, raw.length()));
    }

    private static String cleanLine(String v) {
        return v.replaceFirst("^[-*+]\\s+", "").replaceFirst("^\\d+\\.\\s+", "")
                .replaceAll("[*_`>]", "").strip();
    }

    private static String truncate120(String text) {
        return text.length() > 120 ? text.substring(0, 120) : text;
    }

    /** 分类口径：用户技能取 frontmatter category，缺省按名称关键词推断；工作区沉淀固定一档。 */
    private static String categoryOf(String source, String name, UserSkillStore.InstalledSkill meta) {
        if (WenquSkillRepository.SOURCE_WORKSPACE.equals(source)) {
            return "工作区沉淀";
        }
        if (meta != null && meta.category() != null && !meta.category().isBlank()) {
            return meta.category().trim();
        }
        return guessCategory(name);
    }

    /** 名称关键词推断（用户技能没写 category 时的兜底）：命中不了就归「通用」。 */
    private static String guessCategory(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (n.startsWith("form-") || containsAny(n, "表单", "表格", "子表", "问卷", "登记")) {
            return "表单表格";
        }
        if (containsAny(n, "审查", "review", "代码")) {
            return "代码审查";
        }
        if (containsAny(n, "文档", "写作", "api", "手册")) {
            return "文档写作";
        }
        if (containsAny(n, "设计", "走查", "ui", "视觉")) {
            return "设计走查";
        }
        if (containsAny(n, "检索", "搜索", "crosscheck")) {
            return "检索问答";
        }
        return "通用";
    }

    private static boolean containsAny(String text, String... keys) {
        for (String key : keys) {
            if (text.contains(key)) {
                return true;
            }
        }
        return false;
    }

    private static int resourceCount(AgentSkill s) {
        return s.getResources() == null ? 1 : s.getResources().size() + 1;
    }

    private static long bytes(String s) {
        return s == null ? 0 : s.getBytes(StandardCharsets.UTF_8).length;
    }
}
