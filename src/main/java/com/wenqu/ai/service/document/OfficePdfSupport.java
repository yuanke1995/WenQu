package com.wenqu.ai.service.document;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** PDF 文本提取、页面栅格化与 LibreOffice 格式转换支持。 */
final class OfficePdfSupport {

    private OfficePdfSupport() {
    }

    static String toText(byte[] input) throws IOException {
        try (PDDocument doc = Loader.loadPDF(input)) {
            return new PDFTextStripper().getText(doc);
        }
    }

    /** 将 pdf 按指定页码栅格化为 PNG 字节（每页一张） */
    static List<byte[]> renderPng(byte[] pdf, List<Integer> pages, Integer dpi, int maxPages) throws IOException {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            PDFRenderer renderer = new PDFRenderer(doc);
            int total = doc.getNumberOfPages();
            List<Integer> wanted = (pages == null || pages.isEmpty())
                    ? List.of(1) : pages.stream().filter(p -> p != null && p >= 1 && p <= total)
                    .distinct().limit(maxPages).toList();
            if (wanted.isEmpty()){ throw new IllegalArgumentException("页码超出范围（共 " + total + " 页）"); }
            float d = dpi == null ? 144f : Math.max(72f, Math.min(300f, dpi));
            List<byte[]> out = new ArrayList<>();
            for (int p : wanted) {
                BufferedImage img = renderer.renderImageWithDPI(p - 1, d);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                ImageIO.write(img, "png", bos);
                out.add(bos.toByteArray());
            }
            return out;
        }
    }

    /** 任意受支持格式 → pdf，依赖 LibreOffice（soffice）。 */
    static byte[] toPdf(byte[] input, String srcExt) throws IOException {
        String soffice = findSoffice();
        if (soffice == null) {
            throw new IllegalStateException("未找到 LibreOffice（soffice）：转 PDF / 渲染 PNG 需要它。"
                    + "请安装 LibreOffice（Docker 镜像默认已装），或用环境变量 WENQU_SOFFICE 指向 soffice 可执行文件。");
        }
        Path dir = Files.createTempDirectory("wenqu-office-");
        try {
            Path in = dir.resolve("input." + srcExt);
            Files.write(in, input);
            Path profile = dir.resolve("lo-profile");
            List<String> cmd = new ArrayList<>(List.of(soffice, "--headless", "--norestore", "--nolockcheck",
                    "-env:UserInstallation=" + profile.toUri(),
                    "--convert-to", "pdf", "--outdir", dir.toString(), in.toString()));
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String log;
            try (InputStream is = p.getInputStream()) {
                log = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            }
            if (!p.waitFor(120, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IllegalStateException("LibreOffice 转换超时（120s）");
            }
            if (p.exitValue() != 0) {
                throw new IllegalStateException("LibreOffice 转换失败（exit=" + p.exitValue() + "）：" + tail(log));
            }
            Path pdf = dir.resolve("input.pdf");
            if (!Files.exists(pdf) || Files.size(pdf) == 0) {
                throw new IllegalStateException("LibreOffice 未产出 PDF：" + tail(log));
            }
            return Files.readAllBytes(pdf);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("LibreOffice 转换被中断");
        } finally {
            deleteQuietly(dir);
        }
    }

    /**
     * 找到 soffice：部署级 {@code WENQU_SOFFICE}（或 JVM 属性 {@code office.sofficePath}）优先，
     * 其次常见安装位置与 PATH。刻意不放进系统设置页——这是「这台服务器上装在哪」的部署事实，
     * 不是每次对话要调的行为参数，多一个设置项就多一处要维护的面。
     */
    static String findSoffice() {
        String env = System.getenv("WENQU_SOFFICE");
        if (env != null && !env.isBlank() && new File(env).canExecute()){ return env; }
        String sys = System.getProperty("office.sofficePath");
        if (sys != null && !sys.isBlank() && new File(sys).canExecute()){ return sys; }
        List<String> candidates = List.of(
                "/Applications/LibreOffice.app/Contents/MacOS/soffice",
                "/usr/bin/soffice",
                "/usr/local/bin/soffice",
                "/opt/homebrew/bin/soffice",
                "C:\\Program Files\\LibreOffice\\program\\soffice.exe");
        for (String c : candidates) {
            if (new File(c).canExecute()){ return c; }
        }
        // PATH 兜底
        for (String dir : String.valueOf(System.getenv("PATH")).split(File.pathSeparator)) {
            File f = new File(dir, "soffice");
            if (f.canExecute()){ return f.getAbsolutePath(); }
        }
        return null;
    }

    private static void deleteQuietly(Path dir) {
        try {
            if (dir == null || !Files.exists(dir)){ return; }
            try (var walk = Files.walk(dir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) { }
                });
            }
        } catch (IOException ignored) {
            // 临时目录清理失败不影响业务结果
        }
    }

    private static String tail(String s) {
        if (s == null){ return ""; }
        String t = s.strip();
        return t.length() <= 500 ? t : t.substring(t.length() - 500);
    }
}
