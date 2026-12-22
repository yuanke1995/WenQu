package com.wenqu.ai.startup;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 官方内置知识库空壳补建（不调向量模型、不消耗额度）。
 *
 * <p>只保证「问渠使用手册」库行在新部署里也存在、知识库页能看到官方入口；
 * 文档分块与向量化仍由管理员手动点「同步官方手册」触发（{@link ManualSeedService#syncNow()}），
 * 遵守本包「启动期不许烧用户额度」的铁律。
 *
 * @author yuanke
 */
@Slf4j
@Component
@Order(22)
@RequiredArgsConstructor
public class ManualKbSeedRunner implements ApplicationRunner {

    private final ManualSeedService manualSeedService;

    @Override
    public void run(ApplicationArguments args) {
        try {
            manualSeedService.ensureBuiltinKbShell();
        } catch (Exception e) {
            log.warn("[ManualSeed] 官方内置知识库空壳补建失败（不阻塞启动）: {}", e.toString());
        }
    }
}
