package com.wenqu.ai.parser;

import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.service.config.ConfigService;
import org.springframework.stereotype.Component;

/**
 * Docx 解析配置解析协作者：读取 chunk.maxSize / headingDepth / structural / structuralRatio 并计算边界阈值。
 *
 * <p>从 {@link DocxParser} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
@Component
public class DocxParseConfig {

    private final AppProperties properties;
    private final ConfigService configService;

    public DocxParseConfig(AppProperties properties, ConfigService configService) {
        this.properties = properties;
        this.configService = configService;
    }

    /** 本次解析生效的切分参数。 */
    public record Settings(int maxSize, int maxHeading, boolean structural, int boundaryThreshold) {}

    /** 读取本次解析生效的配置并计算边界优先阈值 = maxSize × ratio。 */
    public Settings load() {
        int maxSize = configService.getInt("chunk.maxSize", properties.getChunk().getMaxSize());
        // 章节标题识别上限层级（chunk.headingDepth，默认 4，归知识库解析参数，改后需重解析生效）
        int maxHeading = Math.max(1, Math.min(6,
                configService.getInt("chunk.headingDepth", properties.getChunk().getHeadingDepth())));
        // 结构感知切分（chunk.structural，默认开，归知识库解析参数）：标题栈 → 章节路径；边界优先阈值 = maxSize × ratio
        boolean structural = configService.getBoolean("chunk.structural", properties.getChunk().isStructural());
        double ratio = Math.min(1.0, Math.max(0.5, configService.getDouble("chunk.structuralRatio", 0.8)));
        return new Settings(maxSize, maxHeading, structural, (int) (maxSize * ratio));
    }
}
