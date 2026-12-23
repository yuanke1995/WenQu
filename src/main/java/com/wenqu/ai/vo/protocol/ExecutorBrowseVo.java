package com.wenqu.ai.vo.protocol;

import java.util.List;

/** 执行器目录浏览结果。 */
public record ExecutorBrowseVo(Object path, List<ExecutorDirVo> dirs) {
}
