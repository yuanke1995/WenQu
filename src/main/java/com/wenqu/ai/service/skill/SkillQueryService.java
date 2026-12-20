package com.wenqu.ai.service.skill;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.skill.SkillStatsStore;
import com.wenqu.ai.skill.UserSkillStore;
import com.wenqu.ai.skill.WenquSkillRepository;
import com.wenqu.ai.service.SessionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 技能只读查询：可用清单、管理清单、使用统计、详情、正文、文件预览与版本历史。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class SkillQueryService {

    private final SkillAccessGuard guard;
    private final WenquSkillRepository skills;
    private final UserSkillStore store;
    private final SkillStatsStore stats;
    private final SessionService sessionService;

    public ResultJson available(String sessionId) {
        String uid = guard.uid();
        var ctx = guard.ctx(uid);
        List<Map<String, Object>> out = new ArrayList<>();
        for (WenquSkillRepository.SkillEntry e : skills.catalog(ctx, sessionId)) {
            out.add(SkillViewAssembler.view(uid, e, null, false, null));
        }
        return ResultJson.ok(out);
    }

    public ResultJson list(String sessionId) {
        String uid = guard.uid();
        var ctx = guard.ctx(uid);
        Map<String, UserSkillStore.InstalledSkill> mine = guard.mine(uid);
        Map<String, Map<String, Object>> statsMap = stats.summary(uid);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (WenquSkillRepository.SkillEntry e : skills.catalog(ctx, sessionId)) {
            rows.add(SkillViewAssembler.view(uid, e, SkillAccessGuard.metaOf(mine, e), false, statsMap));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("skills", rows);
        data.put("limits", store.limits());
        data.put("summary", SkillViewAssembler.summarizeRows(rows));
        return ResultJson.ok(data);
    }

    public ResultJson statsEndpoint(String name) {
        String uid = guard.uid();
        WenquSkillRepository.SkillEntry e = guard.requireEntry(uid, null, name);
        Map<String, Object> d = new LinkedHashMap<>(stats.detail(uid, e.skill().getName()));
        Object recent = d.get("recent");
        if (recent instanceof List<?> rl) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object o : rl) {
                if (!(o instanceof Map<?, ?> r)) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("sessionId", r.get("sessionId"));
                item.put("at", r.get("at"));
                String sid = r.get("sessionId") == null ? "" : String.valueOf(r.get("sessionId"));
                String title = "";
                if (!sid.isBlank()) {
                    try {
                        title = sessionService.titleOf(sid);
                    } catch (RuntimeException ignored) {
                    }
                }
                item.put("title", title == null ? "" : title);
                out.add(item);
            }
            d.put("recent", out);
        }
        return ResultJson.ok(d);
    }

    public ResultJson detail(String name, String sessionId) {
        String uid = guard.uid();
        WenquSkillRepository.SkillEntry e = guard.requireEntry(uid, sessionId, name);
        UserSkillStore.InstalledSkill meta = SkillAccessGuard.metaOf(guard.mine(uid), e);
        Map<String, Object> m = SkillViewAssembler.view(uid, e, meta, true, null);
        m.put("raw", e.skill().getSkillContent());
        List<Map<String, Object>> files = new ArrayList<>();
        if (WenquSkillRepository.SOURCE_USER.equals(e.source())) {
            try {
                UserSkillStore.SkillDetail d = store.detail(uid, e.skill().getName());
                if (d != null) {
                    m.put("raw", store.readContent(uid, e.skill().getName()));
                    for (UserSkillStore.SkillFile f : d.files()) {
                        files.add(SkillViewAssembler.fileView(f));
                    }
                }
            } catch (RuntimeException ex) {
                // 文件清单读失败不影响正文审阅：正文已经在上面了
                m.put("filesError", ex.getMessage());
            }
        } else if (e.skill().getResources() != null) {
            for (Map.Entry<String, String> r : e.skill().getResources().entrySet()) {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("path", r.getKey());
                f.put("size", r.getValue() == null ? 0 : r.getValue().getBytes(StandardCharsets.UTF_8).length);
                f.put("binary", false);
                files.add(f);
            }
        }
        m.put("files", files);
        return ResultJson.ok(m);
    }

    public ResultJson content(String name, String sessionId) {
        String uid = guard.uid();
        WenquSkillRepository.SkillEntry e = guard.requireEntry(uid, sessionId, name);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", e.skill().getName());
        m.put("description", e.skill().getDescription());
        m.put("source", e.source());
        m.put("disabled", e.disabled());
        m.put("content", e.skill().getSkillContent());
        if (WenquSkillRepository.SOURCE_USER.equals(e.source())) {
            m.put("raw", store.readContent(uid, e.skill().getName()));
        }
        return ResultJson.ok(m);
    }

    public ResultJson file(String name, String path) {
        String uid = guard.uid();
        guard.requireMine(uid, name);
        return ResultJson.ok(Map.of("path", path, "content", store.readFile(uid, name, path)));
    }

    public ResultJson versions(String name) {
        String uid = guard.uid();
        guard.requireMine(uid, name);
        return ResultJson.ok(Map.of("versions", store.listVersions(uid, name)));
    }
}
