package com.wenqu.ai.service.document;

import java.io.File;
import java.util.List;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.service.config.ConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 文档模块启动初始化：数据目录校验与上次进程异常退出残留「解析中」文档的对账。
 * <p>从 {@link DocumentService} 抽出，保持原有 @PostConstruct 执行时机与日志口径。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DocumentStartupRecovery {

    private final AiDocumentMapper documentMapper;
    private final ParseQueueService parseQueue;
    private final ConfigService configService;
    private final AppProperties properties;

    @PostConstruct
    void init() {
        // 跨平台保护：Windows 绝对路径（如 D:/xxx、C:\xxx）在非 Windows 系统上会被 Paths.get() 当作
        // 相对路径，拼到 Tomcat 工作目录下导致上传/落盘失败。检测到即回退默认 ./data 并告警。
        String dir = properties.getImages().getDir();
        if (!File.separator.equals("\\") && dir != null && dir.matches("^[A-Za-z]:[\\\\/].*")) {
            log.warn("images.dir 配置为 Windows 路径 {}，当前系统非 Windows，已回退为默认 ./data；"
                    + "请在启动时通过环境变量 AI_IMAGES_DIR 指定正确的绝对路径", dir);
            properties.getImages().setDir("data");
        }
        // 多副本提示：数据目录（源文件/图片/评估集）必须指向共享存储，各副本才能访问同一批产物
        log.info("数据目录: {}（多副本部署请确认所有实例指向同一共享存储）", properties.getImages().getDir());
        recoverStuckParsing();
    }

    /**
     * 启动对账：把上次进程异常退出（崩溃/kill）残留的"解析中"(status=2) 文档复位为解析失败。
     * 这些文档的解析线程已随进程消失，不复位则永久卡在解析中，且 tryLockParsing 会拒绝重解析/替换。
     * 复位为 3（失败）而非 0：其知识块可能只写了一半，需用户显式重解析或重新上传修复；
     * 向量路与关键词路均按 status=0 过滤，status=3 期间残留半成品不会进入检索上下文。
     * <p>
     * 队列化之后多一层判断：崩溃前刚入队或刚被抢占的任务，行还在 c_ai_parse_task 里（租约会由扫描器回收后重跑），
     * 这种不能判失败——判了就丢掉一次本可以自动恢复的解析。只有**没有任何任务行**的残留 status=2 才是真丢失，
     * 才复位为失败等人工处理。
     * <p>
     * 注意：多副本部署时本方法可能复位其他实例正在解析的文档（其检查点会感知并停止）。
     * 若采用多副本，应把 parse.recoverStuckOnStartup 置 false 并改由运维单点执行。
     */
    private void recoverStuckParsing() {
        if (!configService.getBoolean("parse.recoverStuckOnStartup")) {
            log.info("[Recover] 启动对账已关闭（parse.recoverStuckOnStartup=false），跳过 status=2 复位");
            return;
        }
        try {
            List<AiDocument> stuck = documentMapper.selectList(
                    new LambdaQueryWrapper<AiDocument>().eq(AiDocument::getStatus, 2));
            if (stuck.isEmpty()){ return; }
            int recovered = 0, handed = 0;
            for (AiDocument d : stuck) {
                if (parseQueue.hasActiveTask(d.getId())) {
                    handed++;
                    log.warn("[Recover] 文档 {} ({}) 仍有未结束的解析任务，交给队列重跑（不判失败）",
                            d.getFileName(), d.getId());
                    continue;
                }
                documentMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                        .eq(AiDocument::getId, d.getId())
                        .eq(AiDocument::getStatus, 2)
                        .set(AiDocument::getStatus, 3)
                        .set(AiDocument::getFailReason, "服务重启中断解析，请重新解析或重新上传")
                        .set(AiDocument::getParseDesc, "解析中断(服务重启)"));
                recovered++;
                log.warn("[Recover] 复位残留解析中文档: {} ({})", d.getFileName(), d.getId());
            }
            log.info("[Recover] 启动对账完成：复位 {} 个残留'解析中'文档，{} 个已交队列重跑", recovered, handed);
        } catch (Exception e) {
            log.warn("[Recover] 启动对账失败: {}", e.getMessage());
        }
    }
}
