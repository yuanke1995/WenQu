package com.wenqu.ai.skill;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.util.SsrfGuard;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * 技能包 IO：zip 导出/解压、URL 下载、路径相对化与脚本执行位修复。
 */
final class SkillPackageIO {

    private static final String SKILL_FILE = "SKILL.md";
    private static final int MAX_RESOURCE_BYTES = 2 * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 20L * 1024 * 1024;
    private static final int MAX_ZIP_ENTRIES = 240;
    private static final int MAX_FILES = 120;
    private static final int MAX_DEPTH = 8;
    private static final int MAX_URL_BYTES = 512 * 1024;

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private SkillPackageIO() {
    }

    /** 把一条技能打成 zip 流（备份/分享用）。 */
    static void writeZip(Path dir, OutputStream out) throws IOException {
        String dirName = dir.getFileName().toString();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            List<Path> files;
            try (Stream<Path> walk = Files.walk(dir)) {
                files = walk.filter(Files::isRegularFile)
                        .filter(p -> !p.getFileName().toString().startsWith("."))
                        .sorted()
                        .toList();
            }
            for (Path p : files) {
                String rel = dir.relativize(p).toString().replace('\\', '/');
                ZipEntry e = new ZipEntry(dirName + "/" + rel);
                e.setTime(Files.getLastModifiedTime(p).toMillis());
                zos.putNextEntry(e);
                Files.copy(p, zos);
                zos.closeEntry();
            }
        }
    }

    static void extractZip(InputStream in, Path tmp) throws IOException {
        long total = 0;
        int entries = 0;
        int files = 0;
        try (ZipInputStream zis = new ZipInputStream(in, StandardCharsets.UTF_8)) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                entries++;
                if (entries > MAX_ZIP_ENTRIES){ throw new BizException("技能包条目过多（上限 " + MAX_ZIP_ENTRIES + "）"); }
                if (e.isDirectory()){ continue; }
                String rel = normalizeRelative(e.getName(), true);
                if (rel == null){ continue; }
                if (++files > MAX_FILES){ throw new BizException("技能包文件过多（上限 " + MAX_FILES + "）"); }
                Path out = tmp.resolve(rel).normalize();
                if (!out.startsWith(tmp)){ throw new BizException("技能包里有非法路径：" + e.getName()); }
                Files.createDirectories(out.getParent());
                long written = copyLimited(zis, out, MAX_RESOURCE_BYTES);
                total += written;
                if (total > MAX_TOTAL_BYTES){ throw new BizException("技能包解压后过大（上限 " + (MAX_TOTAL_BYTES / 1024 / 1024)
                    + "MB）"); }
                restoreExecBit(out);
            }
        }
        if (files == 0){ throw new BizException("技能包里没有文件"); }
    }

    private static long copyLimited(InputStream in, Path out, long limit) throws IOException {
        long total = 0;
        byte[] buf = new byte[8192];
        try (OutputStream os = Files.newOutputStream(out)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > limit){ throw new BizException("技能包里的单个文件过大（上限 " + (limit / 1024) + "KB）"); }
                os.write(buf, 0, n);
            }
        }
        return total;
    }

    /** 相对路径规范化：拒绝绝对路径、..、盘符、反斜杠；隐藏文件返回 null（跳过）。 */
    static String normalizeRelative(String raw, boolean forZip) {
        if (raw == null){ return null; }
        String p = raw.trim();
        if (p.isEmpty()){ return null; }
        if (p.indexOf('\\') >= 0){ throw new BizException("非法路径（不允许反斜杠）：" + raw); }
        if (p.startsWith("/") || p.matches("^[A-Za-z]:.*")){ throw new BizException("非法路径（不允许绝对路径）：" + raw); }
        List<String> kept = new ArrayList<>();
        for (String part : p.split("/", -1)) {
            String normalized = normalizeRelativePart(part, raw);
            if (normalized == null){ return null; }
            if (!normalized.isEmpty()){ kept.add(normalized); }
        }
        if (kept.isEmpty()){ return null; }
        if (kept.size() > MAX_DEPTH){ throw new BizException("目录层级过深：" + raw); }
        return String.join("/", kept);
    }

    /** 单段路径规范化：空/点跳过（返回空串），隐藏段返回 null，越界即抛错。 */
    private static String normalizeRelativePart(String part, String raw) {
        if (part.isEmpty() || ".".equals(part)){ return ""; }
        if ("..".equals(part)){ throw new BizException("非法路径（不允许 ..）：" + raw); }
        if (part.startsWith(".")){ return null; }
        if (part.length() > 128){ throw new BizException("路径片段过长：" + part); }
        return part;
    }

    static Path locateSkillRoot(Path tmp) {
        if (Files.isRegularFile(tmp.resolve(SKILL_FILE))){ return tmp; }
        List<Path> dirs = new ArrayList<>();
        try (Stream<Path> s = Files.list(tmp)) {
            s.filter(p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> !p.getFileName().toString().startsWith("."))
                    .forEach(dirs::add);
        } catch (IOException e) {
            throw new BizException("读取技能包失败：" + e.getMessage());
        }
        if (dirs.size() == 1 && Files.isRegularFile(dirs.get(0).resolve(SKILL_FILE))) {
            return dirs.get(0);
        }
        throw new BizException("技能包里没有找到 SKILL.md（支持放在根目录，或放在唯一的外层目录里）");
    }

    private static void restoreExecBit(Path file) {
        // 说明：执行位只在宿主 POSIX 上补齐；Windows 宿主无此概念，沙盒侧一律用显式解释器
        // （bash script.sh / python3 x.py）执行，不依赖 ./x.sh，因此不把"可执行"寄托在宿主权限位。
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        boolean script = name.endsWith(".sh") || name.endsWith(".bash") || name.endsWith(".py")
                || name.endsWith(".rb") || name.endsWith(".pl") || name.endsWith(".js") || name.endsWith(".mjs");
        if (!script){ return; }
        try {
            Set<PosixFilePermission> perms = EnumSet.noneOf(PosixFilePermission.class);
            perms.addAll(Files.getPosixFilePermissions(file));
            perms.add(PosixFilePermission.OWNER_EXECUTE);
            perms.add(PosixFilePermission.GROUP_EXECUTE);
            perms.add(PosixFilePermission.OTHERS_EXECUTE);
            Files.setPosixFilePermissions(file, perms);
        } catch (Exception ignored) {
            // 非 POSIX 文件系统（Windows）忽略：脚本能不能执行由运行环境决定
        }
    }

    static String download(URI start) {
        URI current = start;
        for (int hop = 0; hop < 4; hop++) {
            SsrfGuard.requirePublicHost(current);
            HttpRequest req = HttpRequest.newBuilder(current)
                    .timeout(Duration.ofSeconds(15))
                    .header("User-Agent", "wenqu-skill-installer")
                    .GET()
                    .build();
            HttpResponse<InputStream> resp;
            try {
                resp = HTTP.send(req, HttpResponse.BodyHandlers.ofInputStream());
            } catch (Exception e) {
                throw new BizException("下载技能文件失败：" + (e.getMessage() == null ? e.getClass()
                    .getSimpleName() : e.getMessage()));
            }
            int code = resp.statusCode();
            try (InputStream body = resp.body()) {
                if (code >= 300 && code < 400) {
                    String loc = resp.headers().firstValue("Location").orElse(null);
                    if (loc == null || loc.isBlank()){ throw new BizException("下载失败：重定向没有 Location"); }
                    current = current.resolve(loc.trim());
                    continue;
                }
                if (code != 200){ throw new BizException("下载失败：HTTP " + code); }
                byte[] bytes = readLimited(body, MAX_URL_BYTES);
                return new String(bytes, StandardCharsets.UTF_8);
            } catch (BizException e) {
                throw e;
            } catch (Exception e) {
                throw new BizException("读取技能文件失败：" + e.getMessage());
            }
        }
        throw new BizException("重定向次数过多（上限 3 次）");
    }

    private static byte[] readLimited(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            total += n;
            if (total > limit){ throw new BizException("技能文件过大（上限 " + (limit / 1024) + "KB）"); }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
