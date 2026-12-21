package com.wenqu.ai.service.sessionapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.chat.SessionShareService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.session.SessionShareEnabledVo;
import com.wenqu.ai.vo.session.SessionShareRecordVo;
import com.wenqu.ai.vo.session.SessionShareVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/** 会话分享：列表、按会话停用/清除记录、查询/开启/停止。 */
@Service
@RequiredArgsConstructor
public class ChatShareWebService {
    private final SessionShareService sessionShareService;
    private final SessionService sessionService;

    public ResultJson<List<SessionShareRecordVo>> listMySessionShares() {
        return ResultJson.ok(sessionShareService.listMine(RequestUser.uid()));
    }

    public ResultJson<String> stopShareBySession(String sessionId) {
        String uid = RequestUser.uid();
        var share = sessionShareService.get(sessionId);
        if (share == null || !uid.equals(share.getCreatedBy())) {
            throw new BizException(404, "分享记录不存在");
        }
        sessionShareService.disable(sessionId);
        return ResultJson.ok("已停止分享");
    }

    public ResultJson<String> purgeShareRecord(String sessionId) {
        var share = sessionShareService.get(sessionId);
        if (share == null || !RequestUser.uid().equals(share.getCreatedBy())) {
            throw new BizException(404, "分享记录不存在");
        }
        if (share.getEnabled() != null && share.getEnabled() == 1) {
            throw new BizException(400, "该链接仍在生效中，请先停止分享再清除记录");
        }
        sessionShareService.purge(sessionId, RequestUser.uid());
        return ResultJson.ok("记录已清除");
    }

    public ResultJson<SessionShareVo> getSessionShare(String sessionId) {
        sessionService.assertOwned(sessionId, RequestUser.uid());
        var s = sessionShareService.get(sessionId);
        boolean on = s != null && s.getEnabled() != null && s.getEnabled() == 1;
        return ResultJson.ok(new SessionShareVo(
                on,
                on ? s.getToken() : "",
                s == null || s.getVisitCount() == null ? 0 : s.getVisitCount(),
                s == null ? null : s.getLastVisitAt()));
    }

    public ResultJson<SessionShareEnabledVo> enableSessionShare(String sessionId) {
        sessionService.assertOwned(sessionId, RequestUser.uid());
        var s = sessionShareService.enable(sessionId, RequestUser.uid());
        return ResultJson.ok(new SessionShareEnabledVo(true, s.getToken()), "分享链接已生成");
    }

    public ResultJson<String> disableSessionShare(String sessionId) {
        sessionService.assertOwned(sessionId, RequestUser.uid());
        sessionShareService.disable(sessionId);
        return ResultJson.ok("已停止分享");
    }
}
