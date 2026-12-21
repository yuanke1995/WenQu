package com.wenqu.ai.agent.subagent;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.service.agents.ArtifactService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 子智能体分支的回报解析与产物收养：done 载荷拆引用/图片/步数，产物归到父会话。
 *
 * <p>从 {@link SubAgentBranchRuntime} 拆出，保持签名剥离与去重口径不变。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubAgentBranchResultSupport {

    private final ArtifactService artifactService;

    /** 解析后的子轮回报。 */
    record ParsedDone(List<Map<String, Object>> childSources, List<String> childImages, int steps) {
    }

    /** 子轮产物收养结果。 */
    record ArtifactData(List<String> files, List<Map<String, Object>> details) {
    }

    /**
     * 解析子轮 done 载荷：引用、图片与「真执行过的工具步数」，并顺手对齐 workSteps 的 denied 标记。
     * <p>done 的 content 在 runtime.sendSseEvent 里是被当字符串再序列化一次的，所以这里要解两层。
     */
    ParsedDone parseDone(String donePayload, List<Map<String, Object>> workSteps) {
        // 子轮的引用/图片表是父轮续编编号的依据（done 载荷里那份是<b>已签名</b>的展示副本，
        // 存进回报前先把签名参数剥掉，回到与主链路一致的原始 URL）
        List<Map<String, Object>> childSources = new ArrayList<>();
        List<String> childImages = new ArrayList<>();
        int steps = 0;
        try {
            Object parsed = parsePayload(donePayload);
            JSONObject done = parsed instanceof JSONObject o ? o : null;
            if (done != null) {
                JSONArray ss = done.getJSONArray("sources");
                if (ss != null) {
                    appendSources(ss, childSources);
                }
                childImages = rawUrlsOf(done.getList("finalImages", String.class));
                // 「这一支跑了 N 步工具」只数真执行过的：被守卫挡下的那几次工具体一次没跑，
                // 按台账条数算会把"平台只让它试了 4 次"读成"它试了 8 次还没找到"
                JSONArray tc = done.getJSONArray("toolCalls");
                if (tc != null) {
                    steps = countExecutedToolCalls(tc);
                    alignDeniedFlags(tc, workSteps);
                }
            }
        } catch (Exception e) {
            log.warn("[SUBAGENT] 分支回报解析失败（正文照常带回，引用与图片不续编）: {}", e.getMessage());
        }
        return new ParsedDone(childSources, childImages, steps);
    }

    private static Object parsePayload(String donePayload) {
        Object parsed = donePayload == null ? null
                : com.alibaba.fastjson2.JSON.parse(donePayload);
        if (parsed instanceof String s){ parsed = com.alibaba.fastjson2.JSON.parse(s); }
        return parsed;
    }

    private static void appendSources(JSONArray ss, List<Map<String, Object>> childSources) {
        for (int i = 0; i < ss.size(); i++) {
            JSONObject o = ss.getJSONObject(i);
            if (o == null){ continue; }
            Map<String, Object> m = new LinkedHashMap<>(o);
            m.put("images", rawUrlsOf(o.getList("images", String.class)));
            childSources.add(m);
        }
    }

    private static int countExecutedToolCalls(JSONArray tc) {
        int steps = 0;
        for (int i = 0; i < tc.size(); i++) {
            JSONObject o = tc.getJSONObject(i);
            if (o != null && !o.getBooleanValue("denied")){ steps++; }
        }
        return steps;
    }

    /**
     * 产物收养：子轮交付的东西归到父会话，用户在父轮里就点得到（跑完即删的临时会话留不住它）。
     */
    ArtifactData adoptArtifacts(String childSession, String parentSessionId) {
        // 干活视角的产物明细：url/大小/类型随卡落库，卡上的 chips 才点得开；
        // url 剥掉签名参数再存——落库的必须是稳定地址，带时效签名过期就是死链（与 images 同一口径）
        List<String> artifactFiles = new ArrayList<>();
        List<Map<String, Object>> artifactDetail = new ArrayList<>();
        try {
            for (com.wenqu.ai.vo.artifact.ArtifactRowVo a
                    : artifactService.adoptFromSession(childSession, parentSessionId)) {
                if (a.filename() != null){ artifactFiles.add(a.filename()); }
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("f", a.filename());
                // url 剥掉签名参数再存——落库的必须是稳定地址，带时效签名过期就是死链
                if (a.url() != null) {
                    String us = a.url();
                    int q = us.indexOf('?');
                    d.put("u", q > 0 ? us.substring(0, q) : us);
                }
                if (a.size() != null){ d.put("s", a.size().longValue()); }
                if (a.ext() != null && !a.ext().isBlank()){ d.put("e", a.ext()); }
                artifactDetail.add(d);
            }
        } catch (Exception e) {
            log.warn("[SUBAGENT] 分支产物收养失败（回答仍有效，产物留在子会话）: {}", e.getMessage());
        }
        return new ArtifactData(artifactFiles, artifactDetail);
    }

    /** 展示层签名 URL → 原始 URL（与库内/上下文里存的那份同源，才能与主链路的编号表对上） */
    private static List<String> rawUrlsOf(List<String> urls) {
        if (urls == null){ return List.of(); }
        List<String> out = new ArrayList<>();
        for (String u : urls) {
            if (u == null || u.isBlank()){ continue; }
            int q = u.indexOf('?');
            out.add(q > 0 ? u.substring(0, q) : u);
        }
        return List.copyOf(out);
    }

    /**
     * 用子轮 done 载荷的 toolCalls（name + denied）对齐逐步记录：转发帧里的工具卡不带 denied，
     * 「被挡下」与「跑出错」在时间线上是两种话术；顺手补上转发漏采的步（排尾部，无耗时）。
     */
    private static void alignDeniedFlags(JSONArray toolCalls, List<Map<String, Object>> workSteps) {
        if (toolCalls == null || toolCalls.isEmpty()){ return; }
        synchronized (workSteps) {
            for (int i = 0; i < toolCalls.size(); i++) {
                JSONObject o = toolCalls.getJSONObject(i);
                if (o == null || o.getString("name") == null){ continue; }
                String name = o.getString("name");
                boolean denied = o.getBooleanValue("denied");
                boolean matched = false;
                for (Map<String, Object> s : workSteps) {
                    if (name.equals(s.get("n")) && !s.containsKey("d")) {
                        if (denied){ s.put("d", true); }
                        matched = true;
                        break;
                    }
                }
                if (!matched && !denied && workSteps.size() < BranchReport.MAX_STEPS) {
                    // 转发漏采的兜底：没有耗时与中文名，但比时间线上凭空少一步强
                    Map<String, Object> one = new LinkedHashMap<>();
                    one.put("n", name);
                    one.put("s", "done");
                    workSteps.add(one);
                }
            }
        }
    }
}
