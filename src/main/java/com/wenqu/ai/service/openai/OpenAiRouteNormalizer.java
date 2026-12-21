package com.wenqu.ai.service.openai;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OpenAI 兼容网关地址与补全路径归一化（chat / embedding / rerank / models 共用）。
 */
public final class OpenAiRouteNormalizer {

    /** Spring AI 默认补全路径（与 OpenAiApi 默认一致） */
    static final String DEFAULT_COMPLETIONS_PATH = "/v1/chat/completions";

    /** OpenAI SDK 风格版本段尾缀：…/v1 ~ …/v9（如 /compatible-mode/v1、/api/paas/v4、/api/v3、/v2） */
    private static final Pattern VERSION_SUFFIX = Pattern.compile("^(.+)/v([1-9])$");

    private OpenAiRouteNormalizer() {
    }

    /**
     * 网关地址与补全路径归一化：兼容三种主流填写习惯（覆盖主流国产模型 OpenAI 兼容端点）。
     * 仅当 path 未显式配置（空或等于默认值）时对 baseUrl 智能处理：
     * 1) 完整端点粘贴（以 tail 结尾，如 /chat/completions、/embeddings）→ 剥掉尾部；
     * 2) OpenAI SDK 风格版本段尾缀（…/v1、…/compatible-mode/v1、智谱 …/v4、方舟 …/v3、千帆 …/v2）
     *    → 版本段移入 path（根地址+默认path 的拼接结果不变，无损容错）；
     * 显式配置 path 时仅去 baseUrl 尾部斜杠（完全尊重用户拼接结果）。
     * 例：https://open.bigmodel.cn/api/paas/v4 + 默认path → …/api/paas + /v4/chat/completions。
     */
    static String[] normalize(String baseUrl, String completionsPath, String defaultPath, String tail) {
        String url = baseUrl == null ? "" : baseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        String path = completionsPath == null ? "" : completionsPath.trim();
        if (path.isEmpty() || defaultPath.equals(path)) {
            if (url.endsWith(tail)) {
                url = url.substring(0, url.length() - tail.length());
            }
            Matcher m = VERSION_SUFFIX.matcher(url);
            if (m.matches()) {
                url = m.group(1);
                path = "/v" + m.group(2) + tail;
            }
            if (path.isEmpty()) {
                path = defaultPath;
            }
        }
        return new String[]{url, path};
    }
}
