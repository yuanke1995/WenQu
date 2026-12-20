package com.wenqu.ai.service.ocrapi;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.parser.ocr.OcrEngine;
import com.wenqu.ai.service.ConfigService;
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

    public ResultJson health() {
        String current = configService.get("parse.ocrEngine");
        if (current == null || current.isBlank()) current = "none";

        List<Map<String, Object>> list = new ArrayList<>();
        for (OcrEngine engine : engines) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", engine.id());
            m.put("current", engine.id().equals(current));
            long t0 = System.currentTimeMillis();
            String err = engine.checkHealth();
            m.put("costMs", System.currentTimeMillis() - t0);
            m.put("healthy", err == null);
            m.put("message", err == null ? "可用" : err);
            list.add(m);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("current", current);
        out.put("engines", list);
        return ResultJson.ok(out);
    }
}
