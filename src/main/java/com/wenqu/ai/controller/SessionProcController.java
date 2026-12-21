package com.wenqu.ai.controller;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SessionProcKillAllRequest;
import com.wenqu.ai.dto.SessionProcKillRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.sessionprocapi.SessionProcWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.wenqu.ai.vo.session.SessionProcKillVo;
import com.wenqu.ai.vo.session.SessionProcListVo;
import com.wenqu.ai.vo.session.SessionProcLiveVo;

/** 会话后台进程：本类只做 HTTP 路由与 DTO 绑定；逻辑在 service.sessionprocapi.SessionProcWebService。 */
@RestController
@RequestMapping("/api/ai/session/procs")
@RequiredArgsConstructor
@Tag(name = "会话后台进程", description = "本机执行器与沙盒两路的后台进程清单、侧栏计数与停止")
public class SessionProcController {

    private final SessionProcWebService webService;

    @Operation(summary = "会话后台进程清单", description = "本机执行器与沙盒两路合成；"
            + "sides 里分别给 available/reason，读不到不会退成「没有进程」")
    @Permission("sandbox:read")
    @GetMapping
    public ResultJson<SessionProcListVo> list(@RequestParam("sessionId") String sessionId) {
        return webService.list(sessionId);
    }

    @Operation(summary = "各会话后台进程数", description = "两路汇总；partial=true 表示本轮没扫全，结果只多不少")
    @Permission("sandbox:read")
    @GetMapping("/live")
    public ResultJson<SessionProcLiveVo> live() {
        return webService.live();
    }

    @Operation(summary = "停止一棵后台进程树", description = "side=local 走本机执行器、side=sandbox 走沙盒；"
            + "按标记里编的会话再验一次归属，跨会话停不动")
    @Permission("sandbox:run")
    @PostMapping("/kill")
    public ResultJson<SessionProcKillVo> kill(@RequestBody SessionProcKillRequest body) {
        return webService.kill(body);
    }

    @Operation(summary = "停止本会话全部后台进程", description = "本机侧停全部登记进程组；"
            + "沙盒侧只停本会话自己起的（同容器里别的会话不动）")
    @Permission("sandbox:run")
    @PostMapping("/killAll")
    public ResultJson<SessionProcKillVo> killAll(@RequestBody SessionProcKillAllRequest body) {
        return webService.killAll(body);
    }
}
