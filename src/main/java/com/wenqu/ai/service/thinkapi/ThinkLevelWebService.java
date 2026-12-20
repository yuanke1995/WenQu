package com.wenqu.ai.service.thinkapi;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.ThinkLevelRequest;
import com.wenqu.ai.service.ThinkPreferenceService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/** 个人按模型思考档位读写编排。 */
@Service
@RequiredArgsConstructor
public class ThinkLevelWebService {

    private final ThinkPreferenceService thinkPreferenceService;

    public ResultJson levels() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("levels", thinkPreferenceService.levelsOf(RequestUser.uid()));
        return ResultJson.ok(data);
    }

    public ResultJson save(ThinkLevelRequest body) {
        thinkPreferenceService.save(RequestUser.uid(), RequestUser.role(),
                body == null || body.getModel() == null ? null : String.valueOf(body.getModel()),
                body == null || body.getLevel() == null ? null : String.valueOf(body.getLevel()));
        return ResultJson.ok("已保存");
    }
}
