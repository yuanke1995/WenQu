package com.wenqu.ai.controller;

import com.wenqu.ai.vo.ops.ThinkLevelsVo;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.ThinkLevelRequest;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.thinkapi.ThinkLevelWebService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 个人按模型的思考档位记忆：本类只做 HTTP 路由与 DTO 绑定；逻辑在 service.thinkapi.ThinkLevelWebService。 */
@RestController
@RequestMapping("/api/ai/user/think-levels")
@RequiredArgsConstructor
@Tag(name = "思考档位", description = "个人按模型记忆的思考强度（跨设备同步）")
public class ThinkLevelController {

    private final ThinkLevelWebService webService;

    @Operation(summary = "读取本人按模型的思考档位",
            description = "返回 {levels:{\"providerId/modelId\":\"off|on|auto|low|medium|high|xhigh|max\"}}；"
                    + "不在表里的模型=没单独选过，前端按模型登记默认档位显示")
    @Permission("self:preference")
    @GetMapping
    public ResultJson<ThinkLevelsVo> levels() {
        return webService.levels();
    }

    @Operation(summary = "保存某模型的思考档位",
            description = "{\"model\":\"providerId/modelId\",\"level\":\"off|on|auto|low|medium|high|xhigh|max\"}；"
                    + "level 为空串=清除该模型的记忆（回到模型默认）。只写本人，不影响他人")
    @Permission("self:preference")
    @PutMapping
    public ResultJson<String> save(
            @Parameter(description = "{\"model\":\"providerId/modelId\",\"level\":\"high\"}")
            @RequestBody ThinkLevelRequest body) {
        return webService.save(body);
    }
}
