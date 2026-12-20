package com.wenqu.ai.service.credentialapi;

import com.wenqu.ai.dto.CredentialRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.CredentialService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;

/** 工作流凭据接口编排。 */
@Service
@RequiredArgsConstructor
public class CredentialWebService {

    private final CredentialService credentialService;

    public ResultJson list() {
        return ResultJson.ok(credentialService.list(RequestUser.uid()));
    }

    public ResultJson create(CredentialRequest body) {
        return ResultJson.ok(credentialService.create(RequestUser.uid(),
                str(body == null ? null : body.getName()),
                str(body == null ? null : body.getValue()),
                str(body == null ? null : body.getRemark())));
    }

    public ResultJson update(String id, CredentialRequest body) {
        return ResultJson.ok(credentialService.update(RequestUser.uid(), id,
                str(body == null ? null : body.getName()),
                str(body == null ? null : body.getValue()),
                str(body == null ? null : body.getRemark())));
    }

    public ResultJson delete(String id) {
        credentialService.delete(RequestUser.uid(), id);
        return ResultJson.ok(Map.of("id", id));
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }
}
