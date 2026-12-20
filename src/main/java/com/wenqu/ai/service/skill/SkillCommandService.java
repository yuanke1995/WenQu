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
import com.wenqu.ai.vo.skill.SkillBatchItemVo;
import com.wenqu.ai.vo.skill.SkillBatchResultVo;
import com.wenqu.ai.vo.skill.SkillDeleteVo;
import com.wenqu.ai.vo.skill.SkillDisabledVo;
import com.wenqu.ai.vo.skill.SkillRowVo;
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

    public ResultJson<SkillRowVo> create(SkillCreateRequest body) {
        String uid = guard.uid();
        boolean overwrite = Boolean.TRUE.equals(body.getOverwrite());
        UserSkillStore.InstalledSkill s = store.create(uid, body.getName(), body.getDescription(),
                body.getContent(), overwrite, guard.reserved(), body.getCategory());
        skills.invalidate(null);
        return viewResult(uid, s.name(), "已创建");
    }

    public ResultJson<SkillRowVo> install(SkillInstallRequest body) {
        String uid = guard.uid();
        UserSkillStore.InstalledSkill s = store.installUrl(uid, body.getUrl(), body.getName(),
                Boolean.TRUE.equals(body.getOverwrite()), guard.reserved());
        skills.invalidate(null);
        return viewResult(uid, s.name(), "已安装");
    }

    public ResultJson<SkillRowVo> installZip(MultipartFile file, String name, boolean overwrite) {
        String uid = guard.uid();
        UserSkillStore.InstalledSkill s = store.installZip(uid, file, name, overwrite, guard.reserved());
        skills.invalidate(null);
        return viewResult(uid, s.name(), "已安装");
    }

    public ResultJson<SkillRowVo> update(String name, SkillUpdateRequest body) {
        String uid = guard.uid();
        guard.requireMine(uid, name);
        UserSkillStore.InstalledSkill s = store.update(uid, name,
                body.getDescription(), body.getContent(), body.getCategory());
        skills.invalidate(null);
        return viewResult(uid, s.name(), "已保存");
    }

    public ResultJson<SkillRowVo> rollback(String name, SkillRollbackRequest body) {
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

    public ResultJson<SkillBatchResultVo> batch(SkillBatchRequest body) {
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
        List<SkillBatchItemVo> results = new ArrayList<>();
        int ok = 0;
        for (String raw : names) {
            String name = raw == null ? "" : raw.trim();
            try {
                applyBatchItem(uid, action, name);
                results.add(new SkillBatchItemVo(name, true, null));
                ok++;
            } catch (BizException e) {
                results.add(new SkillBatchItemVo(name, false, e.getMessage()));
            }
        }
        if (ok > 0) {
            skills.invalidate(null);
        }
        return ResultJson.ok(new SkillBatchResultVo(results, ok, results.size() - ok),
                "批量完成：成功 " + ok + " 条");
    }

    public ResultJson<SkillDeleteVo> delete(String name) {
        String uid = guard.uid();
        guard.requireMine(uid, name);
        store.delete(uid, name);
        skills.invalidate(null);
        return ResultJson.ok(new SkillDeleteVo(name), "已删除");
    }

    public ResultJson<SkillDisabledVo> disabled(String name, SkillDisabledRequest body) {
        String uid = guard.uid();
        WenquSkillRepository.SkillEntry e = guard.requireEntry(uid, null, name);
        if (WenquSkillRepository.SOURCE_WORKSPACE.equals(e.source())) {
            throw new BizException("工作区技能随会话走，不能单独停用；不需要它时直接忽略即可");
        }
        boolean disabled = Boolean.TRUE.equals(body.getDisabled());
        store.setDisabled(uid, e.skill().getName(), disabled);
        skills.invalidate(null);
        return ResultJson.ok(new SkillDisabledVo(e.skill().getName(), disabled),
                disabled ? "已停用" : "已启用");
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

    private ResultJson<SkillRowVo> viewResult(String uid, String name, String msg) {
        return ResultJson.ok(SkillViewAssembler.view(uid, guard.requireEntry(uid, null, name),
                SkillAccessGuard.metaOf(guard.mine(uid), name), false, null), msg);
    }
}
