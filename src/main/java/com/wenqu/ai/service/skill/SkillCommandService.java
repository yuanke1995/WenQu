package com.wenqu.ai.service.skill;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SkillBatchRequest;
import com.wenqu.ai.dto.SkillCreateRequest;
import com.wenqu.ai.dto.SkillDisabledRequest;
import com.wenqu.ai.dto.SkillInstallRequest;
import com.wenqu.ai.dto.SkillRollbackRequest;
import com.wenqu.ai.dto.SkillUpdateRequest;
import com.wenqu.ai.skill.UserSkillStore;
import com.wenqu.ai.skill.WenquSkillRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 技能写操作编排：新建/URL 安装/zip 安装/编辑/回滚/批量/删除/个人启停。
 * 每次写后失效技能目录缓存；响应统一回单条视图。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class SkillCommandService {

    private final SkillAccessGuard guard;
    private final WenquSkillRepository skills;
    private final UserSkillStore store;

    public ResultJson create(SkillCreateRequest body) {
        String uid = guard.uid();
        boolean overwrite = Boolean.TRUE.equals(body.getOverwrite());
        UserSkillStore.InstalledSkill s = store.create(uid, body.getName(), body.getDescription(),
                body.getContent(), overwrite, guard.reserved(), body.getCategory());
        skills.invalidate(null);
        return viewResult(uid, s.name(), "已创建");
    }

    public ResultJson install(SkillInstallRequest body) {
        String uid = guard.uid();
        UserSkillStore.InstalledSkill s = store.installUrl(uid, body.getUrl(), body.getName(),
                Boolean.TRUE.equals(body.getOverwrite()), guard.reserved());
        skills.invalidate(null);
        return viewResult(uid, s.name(), "已安装");
    }

    public ResultJson installZip(MultipartFile file, String name, boolean overwrite) {
        String uid = guard.uid();
        UserSkillStore.InstalledSkill s = store.installZip(uid, file, name, overwrite, guard.reserved());
        skills.invalidate(null);
        return viewResult(uid, s.name(), "已安装");
    }

    public ResultJson update(String name, SkillUpdateRequest body) {
        String uid = guard.uid();
        guard.requireMine(uid, name);
        UserSkillStore.InstalledSkill s = store.update(uid, name,
                body.getDescription(), body.getContent(), body.getCategory());
        skills.invalidate(null);
        return viewResult(uid, s.name(), "已保存");
    }

    public ResultJson rollback(String name, SkillRollbackRequest body) {
        String uid = guard.uid();
        guard.requireMine(uid, name);
        Object rawTs = body.getTs();
        long ts;
        try {
            ts = rawTs instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(rawTs).trim());
        } catch (Exception e) {
            throw new BizException("缺少版本号 ts");
        }
        UserSkillStore.InstalledSkill s = store.rollback(uid, name, ts);
        skills.invalidate(null);
        return viewResult(uid, s.name(), "已回滚");
    }

    public ResultJson batch(SkillBatchRequest body) {
        String uid = guard.uid();
        String action = body.getAction();
        if (action == null || !Set.of("disable", "enable", "delete").contains(action)) {
            throw new BizException("action 仅支持 disable / enable / delete");
        }
        List<String> names = body.getNames();
        if (names == null || names.isEmpty()) {
            throw new BizException("缺少 names");
        }
        if (names.size() > 100) {
            throw new BizException("单次批量上限 100 条");
        }
        List<Map<String, Object>> results = new ArrayList<>();
        int ok = 0;
        for (String raw : names) {
            String name = raw == null ? "" : raw.trim();
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("name", name);
            try {
                applyBatchItem(uid, action, name);
                r.put("ok", true);
                ok++;
            } catch (BizException e) {
                r.put("ok", false);
                r.put("msg", e.getMessage());
            }
            results.add(r);
        }
        if (ok > 0) {
            skills.invalidate(null);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("results", results);
        out.put("ok", ok);
        out.put("failed", results.size() - ok);
        return ResultJson.ok(out, "批量完成：成功 " + ok + " 条");
    }

    public ResultJson delete(String name) {
        String uid = guard.uid();
        guard.requireMine(uid, name);
        store.delete(uid, name);
        skills.invalidate(null);
        return ResultJson.ok(Map.of("name", name), "已删除");
    }

    public ResultJson disabled(String name, SkillDisabledRequest body) {
        String uid = guard.uid();
        WenquSkillRepository.SkillEntry e = guard.requireEntry(uid, null, name);
        if (WenquSkillRepository.SOURCE_WORKSPACE.equals(e.source())) {
            throw new BizException("工作区技能随会话走，不能单独停用；不需要它时直接忽略即可");
        }
        boolean disabled = Boolean.TRUE.equals(body.getDisabled());
        store.setDisabled(uid, e.skill().getName(), disabled);
        skills.invalidate(null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", e.skill().getName());
        m.put("disabled", disabled);
        return ResultJson.ok(m, disabled ? "已停用" : "已启用");
    }

    private void applyBatchItem(String uid, String action, String name) {
        if (name.isEmpty()) {
            throw new BizException("技能名为空");
        }
        if ("delete".equals(action)) {
            guard.requireMine(uid, name);
            store.delete(uid, name);
            return;
        }
        WenquSkillRepository.SkillEntry e = guard.requireEntry(uid, null, name);
        if (WenquSkillRepository.SOURCE_WORKSPACE.equals(e.source())) {
            throw new BizException("工作区技能随会话走，不能停用");
        }
        store.setDisabled(uid, e.skill().getName(), "disable".equals(action));
    }

    private ResultJson viewResult(String uid, String name, String msg) {
        return ResultJson.ok(SkillViewAssembler.view(uid, guard.requireEntry(uid, null, name),
                SkillAccessGuard.metaOf(guard.mine(uid), name), false, null), msg);
    }
}
