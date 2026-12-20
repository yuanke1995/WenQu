package com.wenqu.ai.service.openai;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;

/**
 * OpenAI 兼容 Embeddings 的向量编码：OpenAI 的 base64 口径是 float32 小端逐元素拼接后 base64。
 *
 * @author yuanke
 */
public final class OpenAiEmbeddingCodec {

    private OpenAiEmbeddingCodec() {
    }

    /** 单个向量 → base64 字符串。 */
    public static String toBase64(float[] vec) {
        ByteBuffer buf = ByteBuffer.allocate(vec.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float v : vec) {
            buf.putFloat(v);
        }
        return Base64.getEncoder().encodeToString(buf.array());
    }
}
