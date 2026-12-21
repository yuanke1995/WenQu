package com.wenqu.ai.service.apiendpointapi;

import com.wenqu.ai.dto.ApiEndpointRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.openai.ApiEndpointService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/** 接口清单查询与手工维护编排。 */
@Service
@RequiredArgsConstructor
public class ApiEndpointWebService {

    private final ApiEndpointService apiEndpointService;

    public ResultJson list(String module, String keyword) {
        return ResultJson.ok(apiEndpointService.list(module, keyword));
    }

    public ResultJson create(ApiEndpointRequest body) {
        return ResultJson.ok(apiEndpointService.create(str(body == null ? null : body.getMethod()),
                str(body == null ? null : body.getPath()),
                str(body == null ? null : body.getName()),
                str(body == null ? null : body.getModule()),
                idList(body == null ? null : body.getMenuIds())), "已登记");
    }

    public ResultJson update(String id, ApiEndpointRequest body) {
        apiEndpointService.update(id, new ApiEndpointService.UpdateCmd(
                str(body == null ? null : body.getMethod()),
                str(body == null ? null : body.getPath()),
                str(body == null ? null : body.getName()),
                str(body == null ? null : body.getModule()),
                idList(body == null ? null : body.getMenuIds())));
        return ResultJson.ok("已保存");
    }

    public ResultJson delete(String id) {
        apiEndpointService.delete(id);
        return ResultJson.ok("已删除");
    }

    private static String str(Object v) {
        if (v == null){ return null; }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    @SuppressWarnings("unchecked")
    private static List<String> idList(Object v) {
        return v instanceof List ? (List<String>) v : null;
    }
}
