package com.wenqu.ai.controller;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.ocrapi.OcrWebService;
import com.wenqu.ai.vo.document.OcrHealthVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** PDF 深度解析引擎健康检查（parse.ocrEngine 配套排障端点）。 */
@RestController
@RequestMapping("/api/ai/ocr")
@RequiredArgsConstructor
@Tag(name = "OCR", description = "PDF 深度解析引擎健康检查（parse.ocrEngine 配套）")
public class OcrController {

    private final OcrWebService webService;

    @Operation(summary = "逐引擎探活", description = "返回当前生效引擎与各版面引擎的健康状态（vision 恒可用，其绑定校验在解析调用点）")
    @Permission("ocr:read")
    @GetMapping("/health")
    public ResultJson<OcrHealthVo> health() {
        return webService.health();
    }
}
