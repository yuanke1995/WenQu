package com.wenqu.ai.service.sessionprocapi;

import org.springframework.stereotype.Service;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SessionProcKillAllRequest;
import com.wenqu.ai.dto.SessionProcKillRequest;
import com.wenqu.ai.service.session.SessionProcService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.session.SessionProcKillVo;
import com.wenqu.ai.vo.session.SessionProcListVo;
import com.wenqu.ai.vo.session.SessionProcLiveVo;
import lombok.RequiredArgsConstructor;

/** 会话后台进程清单与停止动作编排。 */
@Service
@RequiredArgsConstructor
public class SessionProcWebService {

    private final SessionProcService procService;

    public ResultJson<SessionProcListVo> list(String sessionId) {
        return ResultJson.ok(procService.list(sessionId, RequestUser.uid()));
    }

    public ResultJson<SessionProcLiveVo> live() {
        return ResultJson.ok(procService.live(RequestUser.uid()));
    }

    public ResultJson<SessionProcKillVo> kill(SessionProcKillRequest body) {
        String sessionId = str(body == null ? null : body.getSessionId());
        String side = str(body == null ? null : body.getSide());
        String tag = str(body == null ? null : body.getTag());
        if (sessionId.isBlank() || side.isBlank() || tag.isBlank()) {
            return ResultJson.error(400, "缺少会话、来源或进程标识");
        }
        try {
            return ResultJson.ok(procService.kill(sessionId, RequestUser.uid(), side, tag));
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return ResultJson.error(503, e.getMessage());
        }
    }

    public ResultJson<SessionProcKillVo> killAll(SessionProcKillAllRequest body) {
        String sessionId = str(body == null ? null : body.getSessionId());
        String side = str(body == null ? null : body.getSide());
        if (sessionId.isBlank() || side.isBlank()) {
            return ResultJson.error(400, "缺少会话或来源");
        }
        try {
            return ResultJson.ok(procService.killAll(sessionId, RequestUser.uid(), side));
        } catch (IllegalArgumentException e) {
            return ResultJson.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return ResultJson.error(503, e.getMessage());
        }
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }
}
