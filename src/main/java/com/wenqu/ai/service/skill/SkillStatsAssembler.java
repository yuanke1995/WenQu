package com.wenqu.ai.service.skill;

import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.vo.skill.SkillRecentUseVo;
import com.wenqu.ai.vo.skill.SkillStatPointVo;
import com.wenqu.ai.vo.skill.SkillStatsVo;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 技能使用统计的响应装配（从 {@link SkillQueryService} 抽出）。
 *
 * <p>统计存储的返回是动态 Map（键由存储实现决定），装配要逐个键做类型兜底；这些判空与
 * 类型转换堆在查询服务里会把它的分支复杂度推过闸门，而它们与「谁能查、查哪个技能」无关。
 */
@Component
final class SkillStatsAssembler {

    private final SessionService sessionService;

    SkillStatsAssembler(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    /** 统计 Map → 视图：空 Map（该技能从无调用记录）回空态，否则逐项装配。 */
    SkillStatsVo assemble(Map<String, Object> d) {
        if (d == null || d.isEmpty()){ return new SkillStatsVo.Empty(); }
        return new SkillStatsVo.Full(
                intOf(d.get("reads7d")),
                intOf(d.get("reads30d")),
                d.get("lastUsedAt"),
                intSeries(d.get("series7d")),
                points(d.get("series30d")),
                recent(d.get("recent")));
    }

    private static int intOf(Object v) {
        return v instanceof Number n ? n.intValue() : 0;
    }

    private static String textOf(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static List<Integer> intSeries(Object raw) {
        List<Integer> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list){ out.add(intOf(o)); }
        }
        return out;
    }

    private static List<SkillStatPointVo> points(Object raw) {
        List<SkillStatPointVo> out = new ArrayList<>();
        if (!(raw instanceof List<?> list)){ return out; }
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> p)){ continue; }
            out.add(new SkillStatPointVo(textOf(p.get("date")), intOf(p.get("count"))));
        }
        return out;
    }

    /** 最近使用：补会话标题（会话已删则留空），标题读取失败不影响列表。 */
    private List<SkillRecentUseVo> recent(Object raw) {
        List<SkillRecentUseVo> out = new ArrayList<>();
        if (!(raw instanceof List<?> list)){ return out; }
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> r)){ continue; }
            String sid = textOf(r.get("sessionId"));
            out.add(new SkillRecentUseVo(sid.isEmpty() ? null : sid, r.get("at"), titleOf(sid)));
        }
        return out;
    }

    private String titleOf(String sessionId) {
        if (sessionId.isBlank()){ return ""; }
        try {
            String title = sessionService.titleOf(sessionId);
            return title == null ? "" : title;
        } catch (RuntimeException ignored) {
            // 会话已删：标题留空
            return "";
        }
    }
}
