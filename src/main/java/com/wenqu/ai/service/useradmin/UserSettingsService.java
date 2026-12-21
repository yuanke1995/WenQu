package com.wenqu.ai.service.useradmin;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.UserSettingsRequest;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.ops.ConnectivityProbeService;
import com.wenqu.ai.service.user.UserConfigService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.provider.ProviderProbeVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 个人设置（config-schema 个人字段）：读取、保存、联网搜索连通性探测（带覆盖层保存/恢复）。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class UserSettingsService {

    private final UserConfigService userConfigService;
    private final ConfigService configService;
    private final ConnectivityProbeService connectivityProbeService;

    public ResultJson<Map<String, Object>> getSettings() {
        return ResultJson.ok(userConfigService.describe(RequestUser.uid()));
    }

    public ResultJson<ProviderProbeVo> probeWebSearch() {
        String uid = RequestUser.uid();
        Map<String, String> ov = userConfigService.overrides(uid);
        Map<String, String> prevUser = configService.currentUserOverrides();
        Map<String, String> prevOv = configService.currentOverrides();
        configService.putUserOverrides(ov);
        try {
            return ResultJson.ok(connectivityProbeService.probe("webSearch", null, null, null, null));
        } finally {
            configService.clearUserOverrides();
            configService.clearOverride();
            if (!prevOv.isEmpty()) {
                configService.putOverrides(prevOv);
            }
            if (!prevUser.isEmpty()) {
                configService.putUserOverrides(prevUser);
            }
        }
    }

    public ResultJson<Map<String, String>> saveSettings(UserSettingsRequest body) {
        return ResultJson.ok(userConfigService.save(RequestUser.uid(), RequestUser.role(),
                body == null ? Map.of() : body.toMap()), "已保存");
    }
}
