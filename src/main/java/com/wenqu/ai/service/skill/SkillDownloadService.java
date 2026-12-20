package com.wenqu.ai.service.skill;

import com.wenqu.ai.skill.UserSkillStore;
import com.wenqu.ai.skill.WenquSkillRepository;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * 技能包下载（HTTP 适配在服务内完成：内容类型/文件名编码/zip 流写出）。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class SkillDownloadService {

    private final SkillAccessGuard guard;
    private final UserSkillStore store;

    public void download(String name, HttpServletResponse response) throws IOException {
        String uid = guard.uid();
        WenquSkillRepository.SkillEntry e = guard.requireMine(uid, name);
        String safe = e.skill().getName();
        String filename = URLEncoder.encode(safe + ".zip", StandardCharsets.UTF_8).replace("+", "%20");
        response.setContentType("application/zip");
        response.setHeader("Content-Disposition", "attachment; filename*=UTF-8''" + filename);
        store.writeZip(uid, safe, response.getOutputStream());
    }
}
