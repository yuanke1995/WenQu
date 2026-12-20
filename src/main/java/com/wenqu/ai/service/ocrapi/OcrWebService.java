package com.wenqu.ai.service.ocrapi;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.parser.ocr.OcrEngine;
import com.wenqu.ai.service.ConfigService;
import com.wenqu.ai.vo.document.OcrEngineHealthVo;
import com.wenqu.ai.vo.document.OcrHealthVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** OCR 引擎健康检查聚合。 */
@Service
@RequiredArgsConstructor
public class OcrWebService {

    private final List<OcrEngine> engines;
    private final ConfigService configService;

    public ResultJson<OcrHealthVo> health() {
        String current = configService.get("parse.ocrEngine");
        if (current == null || current.isBlank()) current = "none";

        List<OcrEngineHealthVo> list = new ArrayList<>();
        for (OcrEngine engine : engines) {
            long t0 = System.currentTimeMillis();
            String err = engine.checkHealth();
            list.add(new OcrEngineHealthVo(
                    engine.id(),
                    engine.id().equals(current),
                    System.currentTimeMillis() - t0,
                    err == null,
                    err == null ? "可用" : err));
        }
        return ResultJson.ok(new OcrHealthVo(current, list));
    }
}
