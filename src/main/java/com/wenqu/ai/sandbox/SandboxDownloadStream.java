package com.wenqu.ai.sandbox;

import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.Cleaner;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * 分块读取沙盒文件流（对应 SDK {@code download_file} 的 {@code Iterator[bytes]}）。
 *
 * <p>关闭三重保障：迭代自然耗尽即关（ChunkIterator.next）、读流异常先关再抛（ChunkIterator.readChunk）、
 * 其余弃用路径由 {@link #CLEANER} 兜底。
 */
final class SandboxDownloadStream implements Iterable<byte[]> {

    private static final int DOWNLOAD_CHUNK_BYTES = 64 * 1024;

    /** 下载流的弃用兜底：迭代中途异常或调用方放弃迭代（如导出限长、上层 catch 吞错）时，
     *  没有任何代码路径会再调 close()，HTTP 连接只能靠这里在对象不可达后释放 */
    private static final Cleaner CLEANER = Cleaner.create();

    private final InputStream stream;
    private boolean consumed;

    SandboxDownloadStream(InputStream stream) {
        this.stream = stream;
        // 动作只捕获构造参数（流引用），不得捕获 this——否则本对象永远不可达，兜底失效
        CLEANER.register(this, () -> {
            try {
                stream.close();
            } catch (IOException ignored) {
                // best-effort close
            }
        });
    }

    @Override
    public Iterator<byte[]> iterator() {
        if (consumed) {
            return List.<byte[]>of().iterator();
        }
        consumed = true;
        return new ChunkIterator(stream);
    }

    private static final class ChunkIterator implements Iterator<byte[]> {

        private final InputStream stream;
        private byte[] next;

        ChunkIterator(InputStream stream) {
            this.stream = stream;
            this.next = readChunk();
        }

        @Override
        public boolean hasNext() {
            return next != null;
        }

        @Override
        public byte[] next() {
            if (next == null) {
                throw new NoSuchElementException();
            }
            byte[] current = next;
            next = readChunk();
            if (next == null) {
                close();
            }
            return current;
        }

        private byte[] readChunk() {
            try {
                byte[] buffer = new byte[DOWNLOAD_CHUNK_BYTES];
                int read = stream.read(buffer);
                if (read < 0) {
                    return null;
                }
                if (read == buffer.length) {
                    return buffer;
                }
                byte[] trimmed = new byte[read];
                System.arraycopy(buffer, 0, trimmed, 0, read);
                return trimmed;
            } catch (IOException exc) {
                close();
                throw new SandboxProvisionerException("failed to read sandbox file stream", exc);
            }
        }

        private void close() {
            try {
                stream.close();
            } catch (IOException ignored) {
                // best-effort close
            }
        }
    }
}
