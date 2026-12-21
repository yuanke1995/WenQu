package com.wenqu.ai.service.thinkapi;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.ThinkLevelRequest;
import com.wenqu.ai.service.model.ThinkPreferenceService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.ops.ThinkLevelsVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;


/** 个人按模型思考档位读写编排。 */
@Service
@RequiredArgsConstructor
public class ThinkLevelWebService {

    private final ThinkPreferenceService thinkPreferenceService;

    public ResultJson<ThinkLevelsVo> levels() {
        return ResultJson.ok(new ThinkLevelsVo(thinkPreferenceService.levelsOf(RequestUser.uid())));
    }

    public ResultJson<String> save(ThinkLevelRequest body) {
        thinkPreferenceService.save(RequestUser.uid(), RequestUser.role(),
                body == null || body.getModel() == null ? null : String.valueOf(body.getModel()),
                body == null || body.getLevel() == null ? null : String.valueOf(body.getLevel()));
        return ResultJson.ok("已保存");
    }
}
