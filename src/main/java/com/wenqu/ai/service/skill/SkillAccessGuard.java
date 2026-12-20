package com.wenqu.ai.service.skill;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.skill.UserSkillStore;
import com.wenqu.ai.skill.WenquSkillRepository;
import com.wenqu.ai.util.RequestUser;
import io.agentscope.core.agent.RuntimeContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 技能域访问门槛与公共查询：登录身份校验、技能解析（含可见性）、归属（本人可改）、
 * 保留名集合与个人技能元信息索引。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class SkillAccessGuard {

    private final WenquSkillRepository skills;
    private final UserSkillStore store;

    /** 登录身份：写操作不接受 SYSTEM（没有真实登录身份时也不能往 SYSTEM 名下装东西）。 */
    public String uid() {
        String uid = RequestUser.uid();
        if (uid == null || uid.isBlank() || RequestUser.SYSTEM.equals(uid)) {
            throw new BizException(401, "请先登录后再管理技能");
        }
        return uid;
    }

    public RuntimeContext ctx(String uid) {
        return RuntimeContext.builder().userId(uid).sessionId("skill-list").build();
    }

    public WenquSkillRepository.SkillEntry requireEntry(String uid, String sessionId, String name) {
        if (name == null || name.isBlank()) {
            throw new BizException("缺少技能名");
        }
        WenquSkillRepository.SkillEntry e = skills.resolveRef(ctx(uid), sessionId, name.trim());
        if (e == null) {
            throw new BizException("没有这条技能，或它当前对你不可见");
        }
        return e;
    }

    public WenquSkillRepository.SkillEntry requireMine(String uid, String name) {
        WenquSkillRepository.SkillEntry e = requireEntry(uid, null, name);
        if (!WenquSkillRepository.SOURCE_USER.equals(e.source())) {
            throw new BizException("只有你自己安装的技能才能修改/删除（内置技能只读，工作区技能请在对话里让助手改）");
        }
        return e;
    }

    /** 不能被用户技能占用的名字：内置技能名（随版本分发的公共资产不能被新装包顶掉）。 */
    public Set<String> reserved() {
        return new LinkedHashSet<>(skills.builtinNames());
    }

    /** 当前用户的技能元信息，按技能名与目录名双键索引（历史手工目录两者可能不同）。 */
    public Map<String, UserSkillStore.InstalledSkill> mine(String uid) {
        Map<String, UserSkillStore.InstalledSkill> map = new LinkedHashMap<>();
        for (UserSkillStore.InstalledSkill s : store.list(uid)) {
            map.put(s.name(), s);
            map.put(s.dirName(), s);
        }
        return map;
    }

    public static UserSkillStore.InstalledSkill metaOf(Map<String, UserSkillStore.InstalledSkill> mine,
                                                       WenquSkillRepository.SkillEntry e) {
        if (!WenquSkillRepository.SOURCE_USER.equals(e.source())) {
            return null;
        }
        return mine.get(e.skill().getName());
    }

    public static UserSkillStore.InstalledSkill metaOf(Map<String, UserSkillStore.InstalledSkill> mine, String name) {
        return mine.get(name);
    }
}
