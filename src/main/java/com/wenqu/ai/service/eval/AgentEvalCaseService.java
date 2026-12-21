package com.wenqu.ai.service.eval;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AgentEvalCaseMapper;
import com.wenqu.ai.mapper.AgentEvalSuiteMapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AgentEvalCase;
import com.wenqu.ai.model.AgentEvalSuite;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.agenteval.AgentEvalCaseMutationVo;
import com.wenqu.ai.vo.agenteval.AgentEvalCaseVo;
import com.wenqu.ai.vo.agenteval.AgentEvalGenerateVo;
import com.wenqu.ai.vo.agenteval.AgentEvalSuiteDetailVo;
import com.wenqu.ai.vo.agenteval.AgentEvalSuiteVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 智能体评测的套件与用例维护：CRUD、批量增删改、会话采样入口与期望引用标题对照。
 * 从 {@link AgentEvalService} 拆出。
 */
@Component
@RequiredArgsConstructor
class AgentEvalCaseService {

    private final AgentEvalSuiteMapper suiteMapper;
    private final AgentEvalCaseMapper caseMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final AiDocumentMapper documentMapper;
    private final AgentEvalAccess access;
    private final AgentEvalSessionSampler sessionSampler;

    /** 套件（可空）：无套件 = 该智能体「未评测」 */
    AgentEvalSuite suiteOf(String agentId) {
        return suiteMapper.selectOne(new LambdaQueryWrapper<AgentEvalSuite>()
                .eq(AgentEvalSuite::getAgentId, agentId).last("LIMIT 1"));
    }

    /** 套件与用例清单（评测集 Tab）；可读校验与其他读端点同源——不可见的智能体一律 404，不回落空套件 */
    AgentEvalSuiteDetailVo suiteDetail(String agentId) {
        access.mustReadable(agentId);
        AgentEvalSuite suite = suiteOf(agentId);
        List<AgentEvalCase> cases = suite == null ? List.of() : casesOf(suite.getId(), null);
        return new AgentEvalSuiteDetailVo(
                AgentEvalSuiteVo.from(suite),
                cases.stream().map(AgentEvalCaseVo::from).toList(),
                cases.size(),
                refTitlesOf(cases));
    }

    /** 创建/更新套件设置（门槛/通过分/启停/名称）；首个用例建议走 cases 接口 */
    AgentEvalSuite saveSuite(String agentId, Map<String, Object> body) {
        AgentEvalSuite suite = suiteOf(agentId);
        boolean create = suite == null;
        if (create) {
            suite = new AgentEvalSuite();
            suite.setAgentId(agentId);
            suite.setCreatedBy(RequestUser.uid());
        }
        if (body != null) {
            if (body.containsKey("name")){ suite.setName(trimStr(body.get("name"), 100)); }
            if (body.containsKey("thresholdRate")){ suite.setThresholdRate(clampRate(body.get("thresholdRate"), 80)); }
            if (body.containsKey("passScore")){ suite.setPassScore(clampRate(body.get("passScore"), 60)); }
            if (body.containsKey("enabled")){ suite.setEnabled(triInt(body.get("enabled"), 1)); }
        }
        if (suite.getThresholdRate() == null){ suite.setThresholdRate(80.0); }
        if (suite.getPassScore() == null){ suite.setPassScore(60.0); }
        if (suite.getEnabled() == null){ suite.setEnabled(1); }
        if (create){ suiteMapper.insert(suite); }
        else { suiteMapper.updateById(suite); }
        return suite;
    }

    /** 用例清单（enabledFilter: null=全部 / 1=可运行——启用且已采纳，待复核不参与运行与门禁） */
    List<AgentEvalCase> casesOf(String suiteId, Integer enabledFilter) {
        LambdaQueryWrapper<AgentEvalCase> qw = new LambdaQueryWrapper<AgentEvalCase>()
                .eq(AgentEvalCase::getSuiteId, suiteId)
                .orderByAsc(AgentEvalCase::getCreateTime);
        if (enabledFilter != null) {
            qw.eq(AgentEvalCase::getEnabled, enabledFilter);
            if (enabledFilter == 1){ qw.eq(AgentEvalCase::getReviewStatus, "approved"); }
        }
        return caseMapper.selectList(qw);
    }

    /** 批量用例维护：{add:[...], update:[...], delete:[ids]}，一端点收口（前端评测集 Tab 增删改） */
    AgentEvalCaseMutationVo mutateCases(String agentId, JSONObject body) {
        AgentEvalSuite suite = mustSuite(agentId);
        Map<String, Object> out = new LinkedHashMap<>();
        int added = 0;
        int updated = 0;
        int deleted = 0;
        if (body != null) {
            JSONArray add = body.getJSONArray("add");
            if (add != null) {
                added = addCases(agentId, suite.getId(), add);
            }
            JSONArray update = body.getJSONArray("update");
            if (update != null) {
                updated = updateCases(suite.getId(), update);
            }
            JSONArray del = body.getJSONArray("delete");
            if (del != null) {
                deleted = deleteCases(suite.getId(), del);
            }
        }
        return new AgentEvalCaseMutationVo(added, updated, deleted, casesOf(suite.getId(), null).size());
    }

    private int addCases(String agentId, String suiteId, JSONArray add) {
        int added = 0;
        for (int i = 0; i < add.size(); i++) {
            JSONObject c = add.getJSONObject(i);
            AgentEvalCase entity = new AgentEvalCase();
            entity.setSuiteId(suiteId);
            entity.setAgentId(agentId);
            applyCaseFields(entity, c, true);
            if (entity.getQuestion() == null || entity.getQuestion().isBlank()) {
                throw new BizException("用例问题不能为空");
            }
            caseMapper.insert(entity);
            added++;
        }
        return added;
    }

    private int updateCases(String suiteId, JSONArray update) {
        int updated = 0;
        for (int i = 0; i < update.size(); i++) {
            JSONObject c = update.getJSONObject(i);
            String id = c.getString("id");
            AgentEvalCase existing = id == null ? null : caseMapper.selectById(id);
            if (existing == null || !suiteId.equals(existing.getSuiteId())) {
                throw new BizException("用例不存在或不属于该评测集");
            }
            applyCaseFields(existing, c, false);
            caseMapper.updateById(existing);
            updated++;
        }
        return updated;
    }

    private int deleteCases(String suiteId, JSONArray del) {
        int deleted = 0;
        for (int i = 0; i < del.size(); i++) {
            String id = del.getString(i);
            AgentEvalCase existing = id == null ? null : caseMapper.selectById(id);
            if (existing != null && suiteId.equals(existing.getSuiteId())) {
                caseMapper.deleteById(existing.getId());
                deleted++;
            }
        }
        return deleted;
    }

    /** 从会话采样生成用例（入口委托给独立采样协作者） */
    AgentEvalGenerateVo generateFromSessions(String agentId, JSONObject body) {
        return sessionSampler.generateFromSessions(agentId, body);
    }

    /** 期望引用 ID→标题对照（运行详情与评测集复核视图共用）；拿不到标题回落裸 ID */
    Map<String, String> refTitlesOf(List<AgentEvalCase> cases) {
        Set<String> kbIds = new LinkedHashSet<>();
        Set<String> docIds = new LinkedHashSet<>();
        for (AgentEvalCase c : cases) {
            collectIds(c.getExpectedKnowledgeIds(), kbIds);
            collectIds(c.getExpectedDocIds(), docIds);
        }
        Map<String, String> refTitles = new HashMap<>();
        try {
            if (!kbIds.isEmpty()) {
                knowledgeMapper.selectBatchIds(kbIds).forEach(k ->
                        refTitles.put(k.getId(), k.getTitle() == null ? k.getId() : k.getTitle()));
            }
            if (!docIds.isEmpty()) {
                documentMapper.selectBatchIds(docIds).forEach(d ->
                        refTitles.put(d.getId(), d.getFileName() == null ? d.getId() : d.getFileName()));
            }
        } catch (Exception ignored) {
            // 标题对照是展示增强，拿不到就回落 ID
        }
        return refTitles;
    }

    /** 某智能体全部用例的期望引用标题对照（运行详情用） */
    Map<String, String> refTitlesOfAgent(String agentId) {
        return refTitlesOf(caseMapper.selectList(new LambdaQueryWrapper<AgentEvalCase>()
                .eq(AgentEvalCase::getAgentId, agentId)));
    }

    AgentEvalSuite mustSuite(String agentId) {
        AgentEvalSuite s = suiteOf(agentId);
        if (s == null){ throw new BizException("尚未建立评测集，先创建评测集再继续"); }
        return s;
    }

    void insertCase(AgentEvalCase entity) {
        caseMapper.insert(entity);
    }

    AgentEvalCase caseById(String id) {
        return id == null ? null : caseMapper.selectById(id);
    }

    private void collectIds(String json, Set<String> out) {
        try {
            JSONArray arr = JSON.parseArray(json);
            if (arr == null){ return; }
            for (int i = 0; i < arr.size(); i++) {
                String v = arr.getString(i);
                if (v != null && !v.isBlank()){ out.add(v.trim()); }
            }
        } catch (Exception ignored) {
        }
    }

    private void applyCaseFields(AgentEvalCase entity, JSONObject c, boolean create) {
        if (c == null){ return; }
        applyQuestion(entity, c);
        applyIdFields(entity, c);
        applyJudgeMode(entity, c);
        applyNoteTags(entity, c);
        applySource(entity, c, create);
        applyReviewStatus(entity, c);
        if (c.containsKey("originPrefix")){ applyOriginPrefix(entity, c); }
        applyEnabled(entity, c);
        applyDefaults(entity, create);
    }

    private void applyQuestion(AgentEvalCase entity, JSONObject c) {
        if (c.containsKey("question")){ entity.setQuestion(trimStr(c.get("question"), 2000)); }
    }

    private void applyIdFields(AgentEvalCase entity, JSONObject c) {
        if (c.containsKey("expectedKnowledgeIds")) {
            entity.setExpectedKnowledgeIds(idsToJson(c.get("expectedKnowledgeIds")));
        }
        if (c.containsKey("expectedDocIds")){ entity.setExpectedDocIds(idsToJson(c.get("expectedDocIds"))); }
        if (c.containsKey("expectedTools")){ entity.setExpectedTools(idsToJson(c.get("expectedTools"))); }
    }

    private void applyJudgeMode(AgentEvalCase entity, JSONObject c) {
        if (c.containsKey("judgeMode")) {
            String jm = c.getString("judgeMode");
            // 非 strict/open 一律归 NULL=自动推导：期望引用后来增删时自动档要跟着变，不能固化
            entity.setJudgeMode("strict".equals(jm) || "open".equals(jm) ? jm : null);
        }
    }

    private void applyNoteTags(AgentEvalCase entity, JSONObject c) {
        if (c.containsKey("note")){ entity.setNote(trimStr(c.get("note"), 500)); }
        if (c.containsKey("tags")){ entity.setTags(idsToJson(c.get("tags"))); }
    }

    private void applySource(AgentEvalCase entity, JSONObject c, boolean create) {
        if (c.containsKey("source") && create){ entity.setSource(trimStr(c.get("source"), 16)); }
    }

    private void applyReviewStatus(AgentEvalCase entity, JSONObject c) {
        if (c.containsKey("reviewStatus")) {
            String rs = c.getString("reviewStatus");
            if (!"approved".equals(rs) && !"pending".equals(rs)) {
                throw new BizException("复核状态只能是 approved 或 pending");
            }
            entity.setReviewStatus(rs);
        }
    }

    private void applyEnabled(AgentEvalCase entity, JSONObject c) {
        if (c.containsKey("enabled")){ entity.setEnabled(triInt(c.get("enabled"), 1)); }
    }

    private void applyOriginPrefix(AgentEvalCase entity, JSONObject c) {
        // 复核裁剪只动 prefix，sessionId/messageId/answer 快照不接受客户端改写
        JSONObject o = entity.getOrigin() == null || entity.getOrigin().isBlank()
                ? new JSONObject() : JSON.parseObject(entity.getOrigin());
        JSONArray arr = c.getJSONArray("originPrefix");
        JSONArray prefix = new JSONArray();
        int budget = 8000;
        if (arr != null) {
            for (int i = 0; i < Math.min(arr.size(), 20); i++) {
                JSONObject t = arr.getJSONObject(i);
                String role = t == null ? null : t.getString("role");
                if (!"user".equals(role) && !"assistant".equals(role)) {
                    throw new BizException("前文轮次角色只能是 user 或 assistant");
                }
                String content = trimStr(t.getString("content"), 1000);
                if (content == null || content.length() > budget){ continue; }
                budget -= content.length();
                JSONObject pt = new JSONObject();
                pt.put("role", role);
                pt.put("content", content);
                prefix.add(pt);
            }
        }
        o.put("prefix", prefix);
        entity.setOrigin(o.toJSONString());
    }

    private void applyDefaults(AgentEvalCase entity, boolean create) {
        if (create && entity.getSource() == null){ entity.setSource("manual"); }
        if (entity.getEnabled() == null){ entity.setEnabled(1); }
    }

    private String idsToJson(Object v) {
        if (v == null){ return null; }
        if (v instanceof String s){ return s.isBlank() ? null : s; }
        if (v instanceof JSONArray arr){ return arr.isEmpty() ? null : arr.toJSONString(); }
        if (v instanceof List<?> list){ return list.isEmpty() ? null : JSON.toJSONString(list); }
        return String.valueOf(v);
    }

    String normalizeQuestion(String q) {
        return q == null ? "" : q.replaceAll("\\s+", "").toLowerCase();
    }

    static String trimStr(Object v, int max) {
        if (v == null){ return null; }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : (s.length() > max ? s.substring(0, max) : s);
    }

    private static Double clampRate(Object v, double def) {
        if (v == null){ return def; }
        try {
            double d = Double.parseDouble(String.valueOf(v));
            if (Double.isNaN(d) || Double.isInfinite(d)){ return def; }
            return Math.round(Math.min(100, Math.max(0, d)) * 100.0) / 100.0;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static Integer triInt(Object v, int def) {
        if (v == null){ return def; }
        if (v instanceof Boolean b){ return b ? 1 : 0; }
        try {
            return Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
