package com.wenqu.ai.agentx;

/**
 * 流式剥离团队框架的 {@code <system-notification>…</system-notification>} 协议块。
 * <p>团队唤醒轮会把收件箱提示原样带回模型正文；在事件翻译器入口过滤，保证实时 TOKEN、落库正文、
 * blocks 与时间线偏移都基于同一份过滤后的文本，而不是只在展示层删。
 */
final class SystemNotificationFilter {
    private static final String OPEN = "<system-notification>";
    private static final String CLOSE = "</system-notification>";

    private boolean inBlock;
    private boolean skipWhitespace;
    private final StringBuilder pending = new StringBuilder();

    /** 喂入一段模型增量，返回此刻可安全下发的可见正文。 */
    String feed(String delta) {
        if (delta == null || delta.isEmpty()){ return ""; }
        pending.append(delta);
        return drain(false);
    }

    /** 流结束：吐出被当成标签前缀暂时扣住的普通正文。 */
    String flush() {
        return drain(true);
    }

    private String drain(boolean end) {
        String s = pending.toString();
        pending.setLength(0);
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            if (inBlock) {
                int close = s.indexOf(CLOSE, i);
                if (close < 0) {
                    if (!end) {
                        int keep = partialSuffix(s, i, CLOSE);
                        if (keep > 0){ pending.append(s, s.length() - keep, s.length()); }
                    }
                    return out.toString();
                }
                i = close + CLOSE.length();
                inBlock = false;
                skipWhitespace = true;
                continue;
            }
            if (skipWhitespace) {
                while (i < s.length() && Character.isWhitespace(s.charAt(i))){ i++; }
                if (i >= s.length()) {
                    skipWhitespace = !end;
                    return out.toString();
                }
                skipWhitespace = false;
            }
            int open = s.indexOf(OPEN, i);
            if (open < 0) {
                int keep = end ? 0 : partialSuffix(s, i, OPEN);
                out.append(s, i, s.length() - keep);
                if (keep > 0){ pending.append(s, s.length() - keep, s.length()); }
                return out.toString();
            }
            out.append(s, i, open);
            i = open + OPEN.length();
            inBlock = true;
        }
        return out.toString();
    }

    private static int partialSuffix(String s, int from, String tag) {
        int max = Math.min(tag.length() - 1, s.length() - from);
        for (int k = max; k > 0; k--) {
            if (s.regionMatches(s.length() - k, tag, 0, k)){ return k; }
        }
        return 0;
    }
}
