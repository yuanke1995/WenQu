package com.wenqu.ai.controller;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.manualapi.ManualWebService;
import com.wenqu.ai.vo.document.ManualContentVo;
import com.wenqu.ai.vo.document.ManualDocVo;
import com.wenqu.ai.vo.document.ManualSyncVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 帮助中心 / 官方内置手册只读接口。
 * <p>本类只做 HTTP 路由；清单、内容回退与同步编排在 service.manualapi.ManualWebService。
 *
 * @author yuanke
 */
@RestController
@RequestMapping("/api/ai/manual")
@RequiredArgsConstructor
@Tag(name = "帮助中心", description = "问渠使用手册（随版本分发的只读内容）")
public class ManualController {

    private final ManualWebService webService;

    @Operation(summary = "手册篇目列表", description = "随包分发的手册篇目（按文件名编号排序）；登录即可读，不依赖是否已同步")
    @GetMapping("/documents")
    public ResultJson<List<ManualDocVo>> documents() {
        return webService.documents();
    }

    @Operation(summary = "手动同步官方手册", description = "把随包分发的 classpath:manual/*.md 同步进官方内置库（幂等增量："
            + "指纹未变的篇目跳过、不产生向量调用）。仅管理员。升级后需手动触发一次——不会随启动自动执行")
    @Permission("manual:sync")
    @PostMapping("/sync")
    public ResultJson<ManualSyncVo> sync() {
        return webService.sync();
    }

    @Operation(summary = "单篇内容", description = "返回该篇 Markdown 原文；篇目限定为随包分发的手册文件")
    @GetMapping("/documents/{id}/content")
    public ResultJson<ManualContentVo> content(@PathVariable("id") String id) {
        return webService.content(id);
    }
}
