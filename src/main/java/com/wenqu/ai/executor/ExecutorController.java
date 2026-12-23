package com.wenqu.ai.executor;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.wenqu.ai.dto.ExecutorRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.executor.ExecutorDeviceProtocolService;
import com.wenqu.ai.service.executor.ExecutorPairingFacade;
import com.wenqu.ai.service.executor.ExecutorSelfService;
import com.wenqu.ai.vo.protocol.ExecutorEnvelopeVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 本机执行器通道：设备授权码配对 + 轮询/回传（设备令牌）。
 * <p>
 * 本类只做 HTTP 路由与请求 DTO 绑定；配对/自助/设备协议在 service.executor 下服务。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/executor")
@RequiredArgsConstructor
@Tag(name = "本机执行器", description = "用户电脑上的执行器：授权码配对、长轮询取工具调用、回传结果")
public class ExecutorController {

    private final ExecutorPairingFacade pairingFacade;
    private final ExecutorSelfService selfService;
    private final ExecutorDeviceProtocolService protocolService;

    @Operation(summary = "执行器申请授权码", description = "匿名；返回 deviceCode（执行器轮询用）与 userCode（用户在浏览器里输的 6 位码）")
    @PostMapping("/device-code")
    public ExecutorEnvelopeVo createDeviceCode(@RequestBody(required = false) ExecutorRequest body,
                                                HttpServletRequest request) {
        return pairingFacade.createDeviceCode(body, request);
    }

    @Operation(summary = "执行器轮询授权结果", description = "deviceCode 自证；用户确认后一次性返回设备令牌")
    @PostMapping("/device-code/token")
    public ExecutorEnvelopeVo deviceCodeToken(
            @RequestBody(required = false) ExecutorRequest body) {
        return pairingFacade.deviceCodeToken(body);
    }

    @Operation(summary = "查看待确认的授权码", description = "登录态；返回这台电脑的名字与系统，供确认页展示")
    @GetMapping("/device-code")
    public ExecutorEnvelopeVo readDeviceCode(@RequestParam("code") String code) {
        return pairingFacade.readDeviceCode(code);
    }

    @Operation(summary = "确认授权这台电脑", description = "登录态；确认后执行器即可取走设备令牌")
    @PostMapping("/device-code/approve")
    public ExecutorEnvelopeVo approveDeviceCode(@RequestBody(required = false) ExecutorRequest body) {
        return pairingFacade.approveDeviceCode(body);
    }

    @Operation(summary = "已登记的执行器", description = "当前用户的设备清单（不含令牌）")
    @Permission("executor:self")
    @GetMapping("/devices")
    public ExecutorEnvelopeVo devices() {
        return selfService.devices();
    }

    @Operation(summary = "浏览执行器上的目录", description = "只列目录（单层）。path 为空 = 列出执行器授权的根目录。用于「选择工作区目录」")
    @Permission("executor:self")
    @GetMapping("/browse")
    public ExecutorEnvelopeVo browse(@RequestParam("executorId") String executorId,
                                      @RequestParam(value = "path", required = false) String path) {
        return selfService.browse(executorId, path);
    }

    @Operation(summary = "在宿主上弹原生目录选择框", description = "远程浏览器够不到宿主桌面时由执行器代弹系统选择框，返回绝对路径")
    @Permission("executor:self")
    @PostMapping("/pick-dir")
    public ExecutorEnvelopeVo pickDir(@RequestBody(required = false) ExecutorRequest body) {
        return selfService.pickDir(body);
    }

    @Operation(summary = "删除执行器", description = "撤销令牌，立即失效")
    @Permission("executor:self")
    @DeleteMapping("/device/{id}")
    public ExecutorEnvelopeVo revoke(@PathVariable("id") String id) {
        return selfService.revoke(id);
    }

    @Operation(summary = "执行器确认收到调用", description = "设备令牌自证；只标记投递成功，不执行任何操作")
    @PostMapping("/ack")
    public ResponseEntity<String> ack(@RequestHeader(value = "Authorization", required = false) String auth,
                                      @RequestBody(required = false) ExecutorRequest body) {
        return protocolService.ack(auth, body);
    }

    @Operation(summary = "执行器心跳", description = "设备令牌自证；只刷新在线时间，不取任务")
    @PostMapping("/heartbeat")
    public ResponseEntity<String> heartbeat(@RequestHeader(value = "Authorization", required = false) String auth) {
        return protocolService.heartbeat(auth);
    }

    @Operation(summary = "执行器长轮询", description = "没有任务时挂起最多 wait 秒。设备令牌自证，不走登录态")
    @GetMapping("/poll")
    public ResponseEntity<String> poll(@RequestHeader(value = "Authorization", required = false) String auth,
                                       @RequestHeader(value = "X-Wenqu-Executor-Version",
                                           required = false) String agentVersion,
                                       @RequestParam(value = "wait", defaultValue = "25") int wait)
            throws InterruptedException {
        return protocolService.poll(auth, agentVersion, wait);
    }

    @Operation(summary = "执行器回传结果", description = "设备令牌自证；回传调用结果")
    @PostMapping("/result")
    public ResponseEntity<String> result(@RequestHeader(value = "Authorization", required = false) String auth,
                                         @RequestBody String body) {
        return protocolService.result(auth, body);
    }

    @Operation(summary = "本机 OpenSSH 别名清单", description = "读那台电脑的 ~/.ssh/config 里的 Host 别名（新工作区选择用）")
    @Permission("executor:self")
    @GetMapping("/ssh-aliases")
    public ExecutorEnvelopeVo sshAliases(@RequestParam("executorId") String executorId) {
        return selfService.sshAliases(executorId);
    }

    @Operation(summary = "浏览本机 OpenSSH 别名下的远端目录", description = "经那台电脑的本机 ssh 列远端一层目录（只列目录）")
    @Permission("executor:self")
    @GetMapping("/ssh-alias/browse")
    public ExecutorEnvelopeVo sshAliasBrowse(@RequestParam("executorId") String executorId,
                                              @RequestParam("alias") String alias,
                                              @RequestParam(value = "path", required = false) String path) {
        return selfService.sshAliasBrowse(executorId, alias, path);
    }

    @Operation(summary = "测试本机 OpenSSH 别名", description = "body: {executorId, alias}；经那台电脑的本机"
            + " ssh 跑 user@host/uname/pwd")
    @Permission("executor:self")
    @PostMapping("/ssh-alias/test")
    public ExecutorEnvelopeVo sshAliasTest(@RequestBody(required = false) ExecutorRequest body) {
        return selfService.sshAliasTest(body);
    }
}
