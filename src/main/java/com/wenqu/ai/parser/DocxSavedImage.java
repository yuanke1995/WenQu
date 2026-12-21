package com.wenqu.ai.parser;

import java.util.concurrent.CompletableFuture;

/**
 * 已保存图片：URL + 异步生成的描述（flush 时 join）。
 *
 * <p>从 {@link DocxParser} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
record DocxSavedImage(String url, CompletableFuture<String> descFuture) {}
