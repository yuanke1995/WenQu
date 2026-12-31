package com.wenqu.ai.agent.slash;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.run.RunLiveEventPublisher;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.vo.slash.SlashCommandVo;
import lombok.RequiredArgsConstructor;

/**
 * 斜杠命令服务：目录过滤、命令行解析、归属/活轮校验与执行。
 * <p>业务失败一律转成 {@link SlashCommandResult.Kind#ERROR} 结果（前端 toast 文案），
 * 非业务异常照常向上抛出由统一异常处理兜底。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class SlashCommandService {

    private final SlashCommandRegistry registry;
    private final SessionService sessionService;
    private final RunLiveEventPublisher livePublisher;

    /** 目录：requiresSession 命令在无会话时不下发。 */
    public List<SlashCommandVo> catalog(SlashCommandContext ctx) {
        String sid = ctx == null ? null : ctx.sessionId();
        boolean hasSession = sid != null && !sid.isBlank();
        List<SlashCommandVo> out = new ArrayList<>();
        for (SlashCommandDefinition def : registry.all()) {
            if (def.requiresSession() && !hasSession) {
                continue;
            }
            out.add(def.toVo());
        }
        return out;
    }

    /** 执行一条命令行（如 {@code /team on}）。 */
    public SlashCommandResult execute(SlashCommandContext ctx, String line) {
        Parsed parsed = parse(line);
        if (parsed == null) {
            return SlashCommandResult.error("命令格式不对：请以 / 开头，如 /team on");
        }
        SlashCommandDefinition def = registry.find(parsed.name());
        if (def == null) {
            return SlashCommandResult.error("未知命令：/" + parsed.name());
        }
        String sid = ctx.sessionId();
        if (def.requiresSession()) {
            if (sid == null || sid.isBlank()) {
                return SlashCommandResult.error("请先进入一个会话再使用 /" + def.name());
            }
            try {
                sessionService.assertOwned(sid, ctx.uid());
            } catch (BizException e) {
                return SlashCommandResult.error(e.getMessage());
            }
            if (def.mutates() && livePublisher.hasActive(sid)) {
                return SlashCommandResult.error("本轮生成中，请等回答结束后再执行");
            }
        }
        try {
            return def.handler().handle(ctx, parsed.args());
        } catch (BizException e) {
            return SlashCommandResult.error(e.getMessage());
        }
    }

    private record Parsed(String name, String args) {
    }

    /** 解析 {@code /name [args]}：必须 / 开头、命令名非空；其余返回 null。 */
    private static Parsed parse(String line) {
        String raw = line == null ? "" : line.trim();
        if (!raw.startsWith("/") || raw.length() < 2) {
            return null;
        }
        String body = raw.substring(1);
        int ws = -1;
        for (int i = 0; i < body.length(); i++) {
            if (Character.isWhitespace(body.charAt(i))) {
                ws = i;
                break;
            }
        }
        if (ws < 0) {
            return new Parsed(body, "");
        }
        return new Parsed(body.substring(0, ws), body.substring(ws + 1).trim());
    }
}
