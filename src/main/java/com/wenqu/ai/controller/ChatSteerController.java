package com.wenqu.ai.controller;

import com.wenqu.ai.vo.chat.SteerAcceptedVo;
import com.wenqu.ai.vo.chat.SteerDropVo;
import com.wenqu.ai.vo.chat.SteerItemVo;
import com.wenqu.ai.vo.chat.SteerNowVo;
import com.wenqu.ai.dto.ChatSteerQueuedRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SteerRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.chatsteerapi.ChatSteerWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;

/**
 * 运行中插话（steer）：本轮还在跑时补一句方向，以及「生成中先入队、刷新可恢复」的服务端队列。
 * <p>本类只做 HTTP 路由与请求 DTO 绑定；逻辑在 service.chatsteerapi.ChatSteerWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "运行中插话", description = "插话直送、插话队列的入队/投影/发送/丢弃")
public class ChatSteerController {

    private final ChatSteerWebService webService;

    @Operation(summary = "运行中插话", description = "本轮还在跑时补一句方向（steer）：这句话交给框架会话自己送进<b>正在跑的那一轮</b>，"
            + "生效点是下一次模型调用之前——工具循环由框架持有，做不到掐掉正在执行的这一步。"
            + "它同时被落成一条普通用户消息（用户按了发送、话是自己说的，历史里就该长成用户消息的样子），"
            + "返回的 messageId 供前端挂到那颗气泡上。本轮收尾时还没被模型收上的，随 done 事件回落由前端作为同一句话续发。"
            + "单条最长 800 字；可带图片与文档附件（与正常提问同一套校验）：附件正文按 fileId 现读现抽，"
            + "随这句话在下一次模型调用前写进本轮上下文。"
            + "没有在跑的轮 / 不是本人的轮 / 框架拒收（这一轮已经不在执行中）时返回 accepted=false，前端把内容放回输入框即可。")
    @Permission("chat:use")
    @PostMapping("/chat/steer")
    public ResultJson<SteerAcceptedVo> steerChatTurn(@RequestBody SteerRequest body, HttpServletRequest httpRequest) {
        return webService.steerChatTurn(body, httpRequest);
    }

    @Operation(summary = "插话排队（服务端持有，刷新可恢复）", description = "生成中先入队、不发请求；"
            + "drain 由引擎在「这一轮真的开跑」时唤醒，只 steer 进活着的轮，绝不另起一轮。"
            + "入队时同步校验传图（排队期间不会有人再替它过一遍）。")
    @Permission("chat:use")
    @PostMapping("/chat/steer/queue")
    public ResultJson<SteerItemVo> enqueueSteer(@RequestBody SteerRequest body, HttpServletRequest httpRequest) {
        return webService.enqueueSteer(body, httpRequest);
    }

    @Operation(summary = "插话队列投影", description = "还在排队（PENDING）与已送出等模型听到（STEERED）的条目；刷新/换设备据此恢复。")
    @Permission("chat:use")
    @GetMapping("/chat/steer/queue")
    public ResultJson<List<SteerItemVo>> steerQueue(
            @Parameter(description = "会话 ID") @RequestParam("sessionId") String sessionId) {
        return webService.steerQueue(sessionId);
    }

    @Operation(summary = "插话队列·立即发送", description = "把排队的一条送进正在跑的那一轮；没有活轮时返回 accepted=false，"
            + "条目留在队列里等下一次轮开跑（不退回输入框、也不静默丢）。")
    @Permission("chat:use")
    @PostMapping("/chat/steer/queue/{itemId}/steer")
    public ResultJson<SteerNowVo> steerQueued(@PathVariable("itemId") String itemId,
                                  @RequestBody(required = false) ChatSteerQueuedRequest body) {
        return webService.steerQueued(itemId, body);
    }

    @Operation(summary = "插话队列·丢弃", description = "只对还在排队（PENDING）的条目生效；已送出的等模型听到，不能假装撤回。")
    @Permission("chat:use")
    @DeleteMapping("/chat/steer/queue/{itemId}")
    public ResultJson<SteerDropVo> dropQueued(@PathVariable("itemId") String itemId,
                                 @Parameter(description = "会话 ID")
                                 @RequestParam("sessionId") String sessionId) {
        return webService.dropQueued(itemId, sessionId);
    }
}
