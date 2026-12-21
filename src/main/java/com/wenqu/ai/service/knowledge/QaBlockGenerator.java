package com.wenqu.ai.service.knowledge;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.model.Knowledge;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 知识块问答对 LLM 生成协作者：送一块正文给对话模型，解析出若干「问→答」对。
 *
 * <p>从 {@link QaIndexService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
public class QaBlockGenerator {

    /** 送入 LLM 的块正文上限（超出截断：QA 是问法增强，不需要全文） */
    private static final int MAX_CONTENT_CHARS = 3000;
    /** 低于该长度的小块不生成（一段话生成 QA 得不偿失） */
    private static final int MIN_CONTENT_CHARS = 100;

    /** 对话模型（DynamicOpenAiChatModel；无全局兜底模型，生成用模型来自库主个人默认聊天模型） */
    private final ChatModel chatModel;

    public QaBlockGenerator(ChatModel chatModel) {
        this.chatModel = chatModel;
    }

    /** 单块 LLM 生成：只输出 JSON 数组，容忍 ```json 围栏；问法超长截断（列宽 500） */
    public List<String[]> generate(Knowledge k, int n, String model) {
        String content = k.getContent() == null ? "" : k.getContent();
        if (content.length() < MIN_CONTENT_CHARS){ return List.of(); }
        if (content.length() > MAX_CONTENT_CHARS){ content = content.substring(0, MAX_CONTENT_CHARS); }
        String sys = "你是知识库数据加工助手。根据给定文本片段生成 " + n
                + " 个用户最可能提问的问题及对应答案，问法要口语化、贴近真实用户提问。"
                + "只输出 JSON 数组，格式：[{\"q\":\"问题\",\"a\":\"答案\"}]，不要输出任何其他内容。";
        String user = "标题: " + (k.getTitle() == null ? "" : k.getTitle()) + "\n\n" + content;
        String out = chatModel.call(new Prompt(List.of(new SystemMessage(sys), new UserMessage(user)),
                        OpenAiChatOptions.builder().model(model).build()))
                .getResult().getOutput().getText();
        String json = out == null ? "" : out.trim().replaceAll("^```(json)?\\s*|\\s*```$", "");
        JSONArray arr = JSON.parseArray(json);
        List<String[]> pairs = new ArrayList<>();
        if (arr == null){ return pairs; }
        return parsePairs(arr, n, pairs);
    }

    /** 解析模型返回的 JSON 数组，最多取 n 条合法问答对。 */
    private List<String[]> parsePairs(JSONArray arr, int n, List<String[]> pairs) {
        for (int i = 0; i < arr.size() && pairs.size() < n; i++) {
            JSONObject o = arr.getJSONObject(i);
            if (o == null){ continue; }
            String q = o.getString("q");
            if (q == null || q.isBlank()){ continue; }
            q = q.trim();
            String a = o.getString("a") == null ? "" : o.getString("a").trim();
            pairs.add(new String[]{q.length() > 500 ? q.substring(0, 500) : q, a});
        }
        return pairs;
    }
}
