package com.wenqu.ai.sandbox;

import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 沙盒内后台进程的归属标记与扫描/终止（从 {@link ProvisionerSandboxBackend} 抽出）。
 *
 * <p><b>为什么扫 {@code /proc} 而不在 Java 侧记一本台账</b>：进程的真实状态只有容器自己知道。
 * 记一份「我起过什么」的表，就要面对「表说在跑、其实早退了」和反过来的两种漂移（还要处理重启、
 * 多副本、空闲回收后表还留着）；而子进程<b>天然继承</b>环境变量这一条 POSIX 语义，
 * 让标记本身就长在进程上，扫一次就是实况。
 *
 * <p>两条如实原则：
 * <ul>
 *   <li><b>扫不到就返回 null</b>（沙盒不可达/输出被截断）——调用方必须报「读不到」，
 *       不许当成「容器里没有后台进程」；</li>
 *   <li><b>杀不干净要报出来</b>：{@code kill -KILL} 之后 {@code /proc/<pid>} 还会短暂存在
 *       （等父进程回收），当场查会把「已经杀掉」如实报成「幸存」——所以结算要等一拍且认僵尸态。</li>
 * </ul>
 */
@Slf4j
final class SandboxProcTracker {

    /** 进程归属标记的环境变量名。子进程继承它，扫 {@code /proc} 下各进程的 {@code environ} 即可还原。 */
    static final String PROC_TAG_VAR = "WQ_PROC_TAG";

    /** 标记形状：{@code wq1.<会话 id>.<8 位随机>}。会话 id 只留 shell 安全字符，随机位让同一会话两轮可分。 */
    private static final Pattern PROC_TAG_PATTERN =
            Pattern.compile("^wq1\\.([A-Za-z0-9_-]{1,64})\\.([a-f0-9]{8})$");

    /**
     * 扫容器里<b>带着本平台标记</b>的存活进程。
     * <p>输出形状（每行一条，解析在 {@code SandboxProcService}）：
     * <ul>
     *   <li>{@code WQPROC|pid|ppid|已跑秒|标记|命令行}</li>
     *   <li>{@code WQPORT|pid|端口}（{@code ss} 只给得到自己那批，够用）</li>
     * </ul>
     */
    private static final String PROC_SCAN = """
            __ps=$(ps -eo pid=,ppid=,etimes= 2>/dev/null)
            for d in /proc/[0-9]*; do
              [ -r "$d/environ" ] || continue
              __t=$(tr '\\0' '\\n' < "$d/environ" 2>/dev/null | sed -n 's/^WQ_PROC_TAG=//p' | head -1)
              [ -n "$__t" ] || continue
              __p=${d#/proc/}
              __row=$(echo "$__ps" | awk -v p="$__p" '$1==p{print $2" "$3}')
              __pp=${__row%% *}
              __et=${__row##* }
              __cmd=$(tr '\\0' ' ' < "$d/cmdline" 2>/dev/null | head -c 240 | tr '|' '/')
              echo "WQPROC|${__p}|${__pp}|${__et}|${__t}|${__cmd}"
            done
            ss -ltnp 2>/dev/null | awk 'NR>1
                && match($0,/pid=[0-9]+/){p=substr($0,RSTART+4,RLENGTH-4);n=split($4,a,":");print "WQPORT|"p"|"a[n]}'
            echo WQSCAN_DONE""";

    private final ProvisionerSandboxBackend backend;

    SandboxProcTracker(ProvisionerSandboxBackend backend) {
        this.backend = backend;
    }

    /**
     * 给一条会话上下文里的 backend 生成进程归属标记。
     *
     * @return null=没有会话上下文（SYSTEM/空 id），这一路起的进程不进「后台进程」清单
     */
    static String procTagFor(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        String sid = sessionId.strip().replaceAll("[^A-Za-z0-9_-]", "");
        if (sid.length() > 64){ sid = sid.substring(0, 64); }
        if (sid.isEmpty()){ return null; }
        String nonce = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        return "wq1." + sid + "." + nonce;
    }

    /** 标记里编的会话 id；形状不对返回 null（别人手工塞的标记不当会话用）。 */
    static String sessionOfProcTag(String tag) {
        if (tag == null){ return null; }
        Matcher m = PROC_TAG_PATTERN.matcher(tag);
        return m.matches() ? m.group(1) : null;
    }

    /**
     * 扫一遍带标记的存活进程。
     *
     * @return 行列表（含 {@code WQPROC|} 与 {@code WQPORT|} 两类）；<b>null=没扫成</b>（沙盒不可达、
     *         命令没跑完）——调用方必须按「读不到」如实报，不许当成「容器里没有后台进程」
     */
    List<String> scanProcs() {
        ProvisionerSandboxBackend.ExecuteResponse r = backend.executeUntracked(PROC_SCAN, 25);
        if (r.infraError() || r.exitCode() == null || r.exitCode() != 0 || r.output() == null) {
            return null;
        }
        String out = r.output();
        if (!out.contains("WQSCAN_DONE")) {
            return null;   // 输出被截断或掺了别的东西：宁可报读不到，不给一份缺行的清单
        }
        List<String> lines = new ArrayList<>();
        for (String line : out.split("\n")) {
            String s = line.strip();
            if (s.startsWith("WQPROC|") || s.startsWith("WQPORT|")){ lines.add(s); }
        }
        return lines;
    }

    /**
     * 按标记杀掉一棵进程树。
     *
     * @return {@code [已杀掉的 pid 数, 仍幸存的 pid 数]}；null=标记形状不合法或这条通道没做成
     *         （<b>没做成不等于杀干净了</b>，调用方要如实报「停止命令没发出去」）
     */
    int[] killByProcTag(String tag) {
        if (sessionOfProcTag(tag) == null){ return null; }
        ProvisionerSandboxBackend.ExecuteResponse r = backend.executeUntracked(procKillScript(tag), 40);
        if (r.output() == null){ return null; }
        String targets = null;
        String still = null;
        for (String line : r.output().split("\n")) {
            String s = line.strip();
            if (s.startsWith("WQKILLED|")) {
                String[] parts = s.split("\\|", -1);
                targets = parts.length > 1 ? parts[1].strip() : "";
                still = parts.length > 2 ? parts[2].strip() : "";
            }
        }
        if (targets == null){ return null; }// 脚本没跑到结算那一行：读不到，不猜// 脚本没跑到结算那一行：读不到，不猜
        Set<String> alive = new HashSet<>();
        for (String p : still.split(" ")) {
            if (!p.isBlank()){ alive.add(p.strip()); }
        }
        int killed = 0;
        for (String p : targets.split(" ")) {
            if (!p.isBlank() && !alive.contains(p.strip())){ killed++; }
        }
        return new int[]{killed, alive.size()};
    }

    /**
     * 命令超时后补一句实话：这一条在容器里留下了什么还活着。
     *
     * @return null=没扫到 / 扫不到（不硬编一句「有进程」，读不到就照原样回）
     */
    String survivorNote() {
        List<String> lines = scanProcs();
        if (lines == null){ return null; }
        List<String> mine = new ArrayList<>();
        for (String line : lines) {
            if (!line.startsWith("WQPROC|")){ continue; }
            String[] parts = line.split("\\|", 6);
            if (parts.length < 6 || !backend.procTag().equals(parts[4])){ continue; }
            mine.add("pid=" + parts[1] + " " + parts[5]);
        }
        if (mine.isEmpty()){ return null; }
        StringBuilder sb = new StringBuilder("【这条命令留下的进程还在容器里跑，没被杀】共 ")
                .append(mine.size()).append(" 个：\n");
        for (int i = 0; i < Math.min(5, mine.size()); i++) {
            sb.append("  ").append(mine.get(i)).append('\n');
        }
        if (mine.size() > 5){ sb.append("  …其余 ").append(mine.size() - 5).append(" 个略\n"); }
        sb.append("端口/文件锁仍被它占着，原样重跑会撞「address already in use」或互相覆盖。")
                .append("要继续调试：先杀掉它（用户可在对话右侧「后台进程」里停，你也可以让它换个端口重起）。");
        return sb.toString();
    }

    /**
     * 按标记杀整棵进程树：先 TERM 给它一次清理的机会，一秒后对幸存的补 KILL，再等一秒结算。
     * <p>结算<b>必须等一拍</b>且要认僵尸态：{@code kill -KILL} 之后 {@code /proc/<pid>} 还会短暂存在
     * （等父进程回收），当场查会把「已经杀掉」如实报成「幸存」。僵尸态（{@code Z}）进程已经死了、
     * 只剩一条待回收的记录，同样不算幸存。
     * <p>标记已经过 {@link #PROC_TAG_PATTERN} 校验（只含 {@code [A-Za-z0-9_.-]}），
     * 拼进单引号里不构成注入面；这道校验是<b>必须</b>的，标记来自前端请求。
     */
    private static String procKillScript(String tag) {
        return """
                __pids=""
                for d in /proc/[0-9]*; do
                  [ -r "$d/environ" ] || continue
                  if tr '\\0' '\\n' < "$d/environ" 2>/dev/null | grep -qxF 'WQ_PROC_TAG=%1$s'; then
                    __pids="$__pids ${d#/proc/}"
                  fi
                done
                [ -n "$__pids" ] && kill -TERM $__pids 2>/dev/null
                sleep 1
                __left=""
                for p in $__pids; do [ -d "/proc/$p" ] && __left="$__left $p"; done
                [ -n "$__left" ] && kill -KILL $__left 2>/dev/null
                sleep 1
                __still=""
                for p in $__pids; do
                  __st=$(ps -o stat= -p "$p" 2>/dev/null | tr -d ' ')
                  case "$__st" in ''|Z*) ;; *) __still="$__still $p" ;; esac
                done
                echo "WQKILLED|%2$s|%3$s"
                """.formatted(tag, "${__pids## }", "${__still## }");
    }
}
