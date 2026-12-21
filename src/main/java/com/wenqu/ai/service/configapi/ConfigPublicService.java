package com.wenqu.ai.service.configapi;

import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.parser.DocumentParser;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.user.UserConfigService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** 前端运行时公开配置（上传限制、排障显示开关、个人推荐追问开关）。 */
@Service
@RequiredArgsConstructor
public class ConfigPublicService {

    private final ConfigService configService;
    private final List<DocumentParser> parsers;
    private final UserConfigService userConfigService;

    public ResultJson publicConfig() {
        Map<String, Object> upload = new LinkedHashMap<>();
        long maxBytes = ConfigDefaults.UPLOAD_MAX_FILE_SIZE_BYTES;
        if (maxBytes <= 0) {
            maxBytes = 200L * 1024 * 1024;
        }
        upload.put("maxFileSize", maxBytes);
        upload.put("maxFileSizeLabel", fmtSize(maxBytes));
        TreeSet<String> exts = new TreeSet<>();
        for (DocumentParser p : parsers) {
            exts.addAll(p.supportedExts());
        }
        upload.put("allowedExts", new ArrayList<>(exts));

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("upload", upload);

        Map<String, Object> ui = new LinkedHashMap<>();
        ui.put("debugEntry", configService.getBoolean("chat.retrievalDebugEnabled"));
        String relatedRaw = userConfigService.personalValue(
                RequestUser.uid(), "ui.showRelatedSuggestions");
        ui.put("showRelatedSuggestions", relatedRaw == null || relatedRaw.isBlank()
                || "true".equalsIgnoreCase(relatedRaw.trim()));
        resp.put("ui", ui);

        return ResultJson.ok(resp);
    }

    private static String fmtSize(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) {
            return String.format("%.1fGB", bytes / (1024.0 * 1024 * 1024));
        }
        return String.format("%.0fMB", bytes / (1024.0 * 1024));
    }
}
