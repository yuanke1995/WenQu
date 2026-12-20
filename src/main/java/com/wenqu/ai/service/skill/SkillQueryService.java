package com.wenqu.ai.service.skill;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.skill.SkillStatsStore;
import com.wenqu.ai.skill.UserSkillStore;
import com.wenqu.ai.skill.WenquSkillRepository;
import com.wenqu.ai.vo.skill.SkillContentVo;
import com.wenqu.ai.vo.skill.SkillDetailVo;
import com.wenqu.ai.vo.skill.SkillFileContentVo;
import com.wenqu.ai.vo.skill.SkillFileVo;
import com.wenqu.ai.vo.skill.SkillListVo;
import com.wenqu.ai.vo.skill.SkillRowVo;
import com.wenqu.ai.vo.skill.SkillStatsVo;
import com.wenqu.ai.vo.skill.SkillVersionsVo;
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
    private final SkillStatsAssembler statsAssembler;

    public ResultJson<List<SkillRowVo>> available(String sessionId) {
        String uid = guard.uid();
        var ctx = guard.ctx(uid);
        List<SkillRowVo> out = new ArrayList<>();
        for (WenquSkillRepository.SkillEntry e : skills.catalog(ctx, sessionId)) {
            out.add(SkillViewAssembler.view(uid, e, null, false, null));
        }
        return ResultJson.ok(out);
    }

    public ResultJson<SkillListVo> list(String sessionId) {
        String uid = guard.uid();
        var ctx = guard.ctx(uid);
        Map<String, UserSkillStore.InstalledSkill> mine = guard.mine(uid);
        Map<String, Map<String, Object>> statsMap = stats.summary(uid);
        List<SkillRowVo> rows = new ArrayList<>();
        for (WenquSkillRepository.SkillEntry e : skills.catalog(ctx, sessionId)) {
            rows.add(SkillViewAssembler.view(uid, e, SkillAccessGuard.metaOf(mine, e), false, statsMap));
        }
        return ResultJson.ok(new SkillListVo(rows, store.limits(), SkillViewAssembler.summarizeRows(rows)));
    }

    public ResultJson<SkillStatsVo> statsEndpoint(String name) {
        String uid = guard.uid();
        WenquSkillRepository.SkillEntry e = guard.requireEntry(uid, null, name);
        return ResultJson.ok(statsAssembler.assemble(stats.detail(uid, e.skill().getName())));
    }

    public ResultJson<SkillDetailVo> detail(String name, String sessionId) {
        String uid = guard.uid();
        WenquSkillRepository.SkillEntry e = guard.requireEntry(uid, sessionId, name);
        UserSkillStore.InstalledSkill meta = SkillAccessGuard.metaOf(guard.mine(uid), e);
        SkillRowVo row = SkillViewAssembler.view(uid, e, meta, true, null);
        String raw = e.skill().getSkillContent();
        List<SkillFileVo> files = new ArrayList<>();
        String filesError = null;
        if (WenquSkillRepository.SOURCE_USER.equals(e.source())) {
            try {
                UserSkillStore.SkillDetail d = store.detail(uid, e.skill().getName());
                if (d != null) {
                    raw = store.readContent(uid, e.skill().getName());
                    for (UserSkillStore.SkillFile f : d.files()) {
                        files.add(SkillViewAssembler.fileView(f));
                    }
                }
            } catch (RuntimeException ex) {
                // 文件清单读失败不影响正文审阅：正文已经在上面了
                filesError = ex.getMessage();
            }
        } else if (e.skill().getResources() != null) {
            for (Map.Entry<String, String> r : e.skill().getResources().entrySet()) {
                files.add(new SkillFileVo(r.getKey(),
                        r.getValue() == null ? 0 : r.getValue().getBytes(StandardCharsets.UTF_8).length,
                        false));
            }
        }
        return ResultJson.ok(new SkillDetailVo(
                row.name(), row.dirName(), row.ref(), row.description(), row.source(), row.disabled(),
                row.selectable(), row.editable(), row.deletable(), row.disableable(), row.size(),
                row.updatedAt(), row.fileCount(), row.category(), row.reads7d(), row.reads30d(),
                row.lastUsedAt(), row.series7d(), row.bodyExcerpt(), row.content(), raw, files, filesError));
    }

    public ResultJson<SkillContentVo> content(String name, String sessionId) {
        String uid = guard.uid();
        WenquSkillRepository.SkillEntry e = guard.requireEntry(uid, sessionId, name);
        String raw = WenquSkillRepository.SOURCE_USER.equals(e.source())
                ? store.readContent(uid, e.skill().getName()) : null;
        return ResultJson.ok(new SkillContentVo(
                e.skill().getName(), e.skill().getDescription(), e.source(), e.disabled(),
                e.skill().getSkillContent(), raw));
    }

    public ResultJson<SkillFileContentVo> file(String name, String path) {
        String uid = guard.uid();
        guard.requireMine(uid, name);
        return ResultJson.ok(new SkillFileContentVo(path, store.readFile(uid, name, path)));
    }

    public ResultJson<SkillVersionsVo> versions(String name) {
        String uid = guard.uid();
        guard.requireMine(uid, name);
        return ResultJson.ok(new SkillVersionsVo(store.listVersions(uid, name)));
    }
}
