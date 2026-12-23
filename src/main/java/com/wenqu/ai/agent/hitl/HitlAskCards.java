package com.wenqu.ai.agent.hitl;

import java.util.ArrayList;
import java.util.List;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.vo.hitl.HitlAskQuestionVo;
import lombok.extern.slf4j.Slf4j;

/**
 * askUser 提问卡的题面解析与下发载荷（落库 request_args 与恢复端点共用一份口径）。
 */
@Slf4j
public final class HitlAskCards {

    /** askUser 的单题内部表示（落库与下发的形状都从它派生）。 */
    public record QItem(String topic, String question, List<String> options, boolean multi) {
    }

    private HitlAskCards() {
    }

    /**
     * 从落库 request_args 还原问题列表（{questions:[{topic?,question,options,multi?}]}）。
     * {@code multi} 走 {@code getBooleanValue}：缺字段与显式 false 都是单选。
     */
    public static List<QItem> parseQuestions(String argsJson) {
        List<QItem> out = new ArrayList<>();
        try {
            JSONObject args = JSON.parseObject(argsJson);
            if (args == null) {
                return out;
            }
            JSONArray arr = args.getJSONArray("questions");
            if (arr == null) {
                return out;
            }
            for (int i = 0; i < arr.size(); i++) {
                JSONObject o = arr.getJSONObject(i);
                if (o == null) {
                    continue;
                }
                String q = o.getString("question");
                if (q == null || q.isEmpty()) {
                    continue;
                }
                JSONArray opts = o.getJSONArray("options");
                List<String> os = opts == null ? List.of() : opts.toJavaList(String.class);
                // 读侧同口径兜底：历史卡（options 空 + multi:true）不再下发「可多选」
                boolean multi = o.getBooleanValue("multi") && !os.isEmpty();
                out.add(new QItem(o.getString("topic") == null ? "" : o.getString("topic"),
                        q, os, multi));
            }
        } catch (Exception e) {
            log.warn("[ASK] 解析提问参数失败: {}", e.getMessage());
        }
        return out;
    }

    /** 问题列表 → 恢复端点用的 Map 数组（与实时卡同形）。 */
    public static List<HitlAskQuestionVo> questionsPayload(List<QItem> qs) {
        return qs.stream()
                .map(x -> new HitlAskQuestionVo(x.topic().isEmpty() ? null : x.topic(),
                        x.question(), x.options(), x.multi() ? Boolean.TRUE : null))
                .toList();
    }
}
