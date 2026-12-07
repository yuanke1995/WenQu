package com.wenqu.ai.sandbox;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.Set;
import java.util.HexFormat;

import lombok.extern.slf4j.Slf4j;

/**
 * 沙盒 backend（对应参考实现 backends/sandbox/backend.py 的 {@code ProvisionerSandboxBackend}）。
 *
 * <p>逐字对齐：模块级常量与错误文案、路径/权限纯逻辑（_normalize_path / _is_same_or_child /
 * _path_overlaps_root / _glob_for_search_root / _can_read_path / _can_list_path / _can_write_path /
 * _readable_search_paths / _filter_readable_*）、文件分类（_read_file_kind / _get_file_type）、
 * 行窗口（_read_window）、结果塑形（_text_read_result / _normalize_read_content / _describe_read_error /
 * _looks_like_binary / _is_missing_file_error）、安全脚本生成（_ensure_parent_directory /
 * upload_authorized_file_from_path / list_authorized_directory / create_authorized_directory /
 * delete_authorized_path / _download_scoped_file_to_path）与错误映射（_raise_authorized_path_operation_error）。
 *
 * <h3>能力差异（显式标注）</h3>
 * <ul>
 *   <li>参考实现继承 deepagents 的沙盒 backend 基类并经 {@code agent_sandbox} Python SDK 持有一个
 *       {@code Sandbox} / {@code AsyncSandbox} 远程 client。本工程未照搬 deepagents 框架，I/O 动词
 *       （read_file / shell.exec_command / list_path / find_files / write_file / str_replace_editor /
 *       upload_file / download_file）经 {@link SandboxRuntimeClient} 接口隔离，{@link #buildClient} 返回
 *       {@link AgentSandboxRuntimeClient}（按 SDK 的 wire 契约重建 file / shell 两组端点）。
 *       运行仍以沙盒 runtime 在线为前提，不可达时按异常上抛——<b>绝不静默成功</b>。</li>
 *   <li>{@code deepagents.backends.sandbox.MAX_BINARY_BYTES} 为框架常量，本工程以 {@code SandboxFileReader.MAX_BINARY_BYTES}
 *       取代并标注（预览上限）。</li>
 *   <li>{@code deepagents.backends.utils._get_file_type} 为 magic 嗅探，本工程以扩展名启发式
 *       {@link #getFileType} 取代（未知扩展名默认 text；已知音视频/归档/可执行扩展名判 binary）。</li>
 *   <li>参考实现 {@code grep} 委托 deepagents 基类扫描；本工程以 {@link #superGrep} 提供等价进程内实现
 *       （find_files + 读 + 正则），能力差异仅在于实现位置。</li>
 *   <li>{@code write} 为<b>创建或整体替换</b>——对齐 deepagents 现行
 *       {@code write_file} 语义，理由见方法注释。</li>
 * </ul>
 */
/**
 * <p><b>移植来源</b>：本类整体照搬问渠新栈
 * {@code com.wenqu.wenqu.agents.backends.sandbox.ProvisionerSandboxBackend}（1586 行，含全部
 * 路径/权限纯逻辑、结果塑形、安全脚本生成与结果 DTO）。移植时只动了四处，都是环境差异：
 * <ul>
 *   <li>虚拟根由{@code BackendPaths} 的静态常量改为构造期从 provider（读 {@code sandbox.*} 配置）取值
 *       ——新栈读环境变量 {@code SANDBOX_VIRTUAL_PATH_PREFIX}，本工程配置唯一来源是 config-schema。</li>
 *   <li>执行超时与输出上限同上（新栈读 {@code SANDBOX_EXEC_TIMEOUT_SECONDS} / {@code SANDBOX_MAX_OUTPUT_BYTES}）。</li>
 *   <li>runtime client 的 token 由 {@code provider.token()} 静态取用
 *       改为 {@code provider.token()}（本工程没有静态单例）。</li>
 *   <li>去掉 {@code BackendPaths} 依赖（它其余方法是「工作区目录 ↔ 沙盒路径」的双向映射，
 *       本工程不挂工作区，不做该映射）。</li>
 * </ul>
 * <p><b>未接线（显式标注）</b>：{@code downloadAuthorizedFileToPath} / {@code uploadAuthorizedFileFromPath} /
 * {@code listAuthorizedDirectory} / {@code createAuthorizedDirectory} / {@code deleteAuthorizedPath}
 * 这五个「授权文件搬运」方法在新栈服务于「技能投影 + 大结果落盘」，本工程当前只接线
 * {@code execute} / {@code read} / {@code write} / {@code edit} / {@code ls} / {@code downloadFiles}
 * （见 {@code SandboxTools} 与沙盒浏览端点），其余方法保留原样但暂未接线——不是遗漏，是等对应的
 * 使用场景出现（如产物从沙盒落回「我的产物」的批量/目录形态）再接。
 */
@Slf4j
public class ProvisionerSandboxBackend implements SandboxFsBackend {

    /** 沙盒内 user-data 虚拟根（可读写；新栈读 SANDBOX_VIRTUAL_PATH_PREFIX）。 */
    private final String userDataRoot;
    private final ProvisionerSandboxProvider provider;
    private final String threadId;
    private final String uid;
    private final String workdirPath;
    private final boolean inheritEnv;
    private final boolean createIfMissing;
    /** 权限档位 danger-full-access：true 时写类工具不再限定在沙盒根目录内（见 writableRoots） */
    private final boolean unrestrictedWrites;
    private final int commandTimeoutSeconds;
    private final int maxOutputBytes;
    /**
     * 这一条 backend 跑出去的命令留下的进程该记在谁头上（见 {@link #procTagFor}）。
     * <p>null = 不起标记：工作流代码节点、定时任务那一路没有会话上下文，它们漏下的进程
     * 不进对话页那张「后台进程」卡（它们的账在运行历史里）。
     */
    private final String procTag;

    // 测试覆盖：绕过 provider / 远程 client 构造（对应参考单测的 monkeypatch _get_client / _provider）。
    SandboxConnection overrideConnection;
    SandboxRuntimeClient overrideClient;

    public ProvisionerSandboxBackend(
            ProvisionerSandboxProvider provider,
            String threadId,
            String uid,
            String workdirPath,
            boolean createIfMissing,
            boolean inheritEnv) {
        this(provider, threadId, uid, workdirPath, createIfMissing, inheritEnv, false);
    }

    /**
     * @param unrestrictedWrites 权限档位的 {@code danger-full-access}：写类工具不再限定在沙盒根目录内。
     *                           默认 false=只可写 {@code userDataRoot}。
     *                           档位是<b>本轮</b>属性，所以它经构造参数进来而不是读全局配置——同一会话两轮可以不同档。
     */
    public ProvisionerSandboxBackend(
            ProvisionerSandboxProvider provider,
            String threadId,
            String uid,
            String workdirPath,
            boolean createIfMissing,
            boolean inheritEnv,
            boolean unrestrictedWrites) {
        this(provider, threadId, uid, workdirPath, createIfMissing, inheritEnv, unrestrictedWrites, null);
    }

    public ProvisionerSandboxBackend(
            ProvisionerSandboxProvider provider,
            String threadId,
            String uid,
            String workdirPath,
            boolean createIfMissing,
            boolean inheritEnv,
            boolean unrestrictedWrites,
            String procTag) {
        this.provider = provider;
        this.unrestrictedWrites = unrestrictedWrites;
        this.threadId = threadId == null ? "" : threadId.strip();
        if (this.threadId.isEmpty()) {
            throw new IllegalArgumentException("thread_id is required for ProvisionerSandboxBackend");
        }
        this.uid = uid == null ? "" : uid.strip();
        if (this.uid.isEmpty()) {
            throw new IllegalArgumentException("uid is required for ProvisionerSandboxBackend");
        }
        this.inheritEnv = inheritEnv;
        this.createIfMissing = createIfMissing;
        this.workdirPath = workdirPath == null ? "" : workdirPath.strip();
        this.userDataRoot = provider.virtualPathPrefix();
        this.commandTimeoutSeconds = provider.commandTimeoutSeconds();
        this.maxOutputBytes = provider.maxOutputBytes();
        this.procTag = procTag;
    }

    // ==================== 路径 / 权限纯逻辑 ====================

    static String normalizePath(String path) {
        return SandboxPaths.normalizeAbsolutePath(path);
    }

    /** candidate 是否为 ancestor 自身或其后裔（对应 _is_same_or_child）。 */
    static boolean isSameOrChild(String candidate, String ancestor) {
        return SandboxPaths.isSameOrChild(candidate, ancestor);
    }

    static boolean pathOverlapsRoot(String path, String root) {
        return isSameOrChild(path, root) || isSameOrChild(root, path);
    }



    private List<String> readableRoots() {
        return List.of(userDataRoot);
    }

    private List<String> writableRoots() {
        // 全自主档放开到容器根：/home/gem 之下的其它目录（~/.cache、pip 的 site-packages 等）
        // 也在同一个会话级容器里，不是别人碰得到的目录
        return unrestrictedWrites ? List.of("/") : List.of(userDataRoot);
    }

    private boolean canReadPath(String path) {
        for (String root : readableRoots()) {
            if (isSameOrChild(path, root)) {
                return true;
            }
        }
        return false;
    }

    private boolean canListPath(String path) {
        for (String root : readableRoots()) {
            if (pathOverlapsRoot(path, root)) {
                return true;
            }
        }
        return false;
    }

    private boolean canWritePath(String path) {
        for (String root : writableRoots()) {
            if (isSameOrChild(path, root)) {
                return true;
            }
        }
        return false;
    }

    // ==================== 围栏入口（框架文件系统主链路也走这里） ====================

    /**
     * 读写授权判据的<b>唯一入口</b>：{@link #read} / {@link #write} 与框架文件系统
     * {@link ProvisionerSandboxFilesystem} 的每条结构化 I/O 都先过这里，不许另写一份前缀判断。
     *
     * @return null=放行；否则返回给模型/调用方的错误串
     */
    String guardRead(String path) {
        String normalized;
        try {
            normalized = normalizePath(path);
        } catch (RuntimeException e) {
            return "Error: Invalid path '" + path + "': " + e.getMessage();
        }
        return canReadPath(normalized) ? null : "Error: " + SandboxPathRules.permissionError("read", normalized);
    }

    String guardList(String path) {
        String normalized;
        try {
            normalized = normalizePath(path);
        } catch (RuntimeException e) {
            return "Error: Invalid path '" + path + "': " + e.getMessage();
        }
        return canListPath(normalized) ? null : "Error: " + SandboxPathRules.permissionError("list", normalized);
    }

    String guardWrite(String path) {
        String normalized;
        try {
            normalized = normalizePath(path);
        } catch (RuntimeException e) {
            return "Error: Invalid path '" + path + "': " + e.getMessage();
        }
        return canWritePath(normalized) ? null : "Error: " + SandboxPathRules.permissionError("write", normalized);
    }

    private List<String> readableSearchPaths(String path) {
        if (canReadPath(path)) {
            return List.of(path);
        }
        List<String> result = new ArrayList<>();
        for (String root : readableRoots()) {
            if (isSameOrChild(root, path)) {
                result.add(root);
            }
        }
        return result;
    }



    // ==================== 文件分类 / 行窗口 ====================

    /** 扩展名启发式文件类型（对应 deepagents _get_file_type；能力差异见类注释）。 */


    // ==================== 连接 / client ====================

    public String id() {
        return ProvisionerSandboxProvider.sandboxIdForThread(threadId, uid);
    }

    SandboxConnection getConnection() {
        if (overrideConnection != null) {
            return overrideConnection;
        }
        SandboxConnection connection = provider.get(threadId, uid, createIfMissing, inheritEnv, workdirPath);
        if (connection == null) {
            throw new RuntimeException("sandbox is unavailable for thread " + threadId);
        }
        return connection;
    }

    SandboxRuntimeClient getClient() {
        if (overrideClient != null) {
            return overrideClient;
        }
        // 包一层自愈：容器被带外删除（docker rm / provisioner 重启）时，缓存里的 URL 已死，
        // 正常空闲回收会摘缓存但带外删除绕过那条路 → 当场摘缓存重建并重试一次，
        // 而不是让用户看到「404 sandbox not found」。收口在这一处，所有文件/shell 操作自动受益。
        return new SelfHealingRuntimeClient(
                provider,
                threadId,
                uid,
                buildClient(getConnection().getSandboxUrl()),
                () -> buildClient(this.getConnectionFresh().getSandboxUrl()));
    }

    /** 自愈重建用：强制丢掉本作用域缓存再取一次连接（否则又拿到同一个死 URL） */
    private SandboxConnection getConnectionFresh() {
        provider.invalidate(threadId, uid);
        SandboxConnection connection = getConnection();
        if (connection == null) {
            throw new RuntimeException("sandbox is unavailable for thread " + threadId);
        }
        return connection;
    }

    /** 构造沙盒 runtime 远程 client（对应 _build_client / _build_async_client）。 */
    SandboxRuntimeClient buildClient(String sandboxUrl) {
        return new AgentSandboxRuntimeClient(
                sandboxUrl,
                provider.token(),
                Duration.ofSeconds(commandTimeoutSeconds));
    }

    /** 显式确保本实例 sandbox 已创建并返回稳定 ID（对应 ensure_available）。 */
    public String ensureAvailable() {
        getClient();
        return id();
    }

    // ==================== 读 ====================

    private final SandboxFileReader fileReader = new SandboxFileReader(this);

    /** 文本/图片读取（语义见 {@link SandboxFileReader}）。 */
    public ReadResult read(String file_path) {
        return fileReader.read(file_path);
    }

    /** 带行窗口的读取（offset 0-based，limit 行数；limit≤0 = 明确要求 0 行）。 */
    public ReadResult read(String file_path, int offset, Integer limit) {
        return fileReader.read(file_path, offset, limit);
    }

    /** 读原始字节（整体）。 */
    private byte[] readBinary(String path) {
        return readBinary(path, 0, null);
    }

    private byte[] readBinary(String path, int offset, Integer limit) {
        int[] window = SandboxPathRules.readWindow(offset, limit);
        SandboxRuntimeClient client = getClient();
        SandboxRuntimeClient.SandboxReadFileResult result = client.readFile(
                path, window[0], limit == null ? null : window[1]);
        return normalizeReadContent(result);
    }

    private static byte[] normalizeReadContent(SandboxRuntimeClient.SandboxReadFileResult result) {
        if (result.content() == null) return new byte[0];
        if ("base64".equalsIgnoreCase(result.encoding())) return java.util.Base64.getDecoder().decode(result.content());
        return result.content();
    }

    // ==================== 执行 ====================

    /**
     * 交给上层留存的全文上限（字符）：留存侧本身落盘只留前 4M 字，再大拿着也只是把整块老生代占在这一轮上。
     */
    private static final int MAX_FULL_OUTPUT_CHARS = 6 * 1024 * 1024;
    /**
     * 沙盒里「工作目录」的容器内路径。
     *
     * <p><b>为什么要在 Java 侧 cd</b>：runtime 的 {@code /v1/shell/exec} 固定在 {@code /home/gem} 执行
     * （传 {@code cwd}/{@code workdir} 都被忽略），而 {@code /home/gem/user-data} 才是挂到宿主的工作区目录。
     * 不 cd 的后果不是"路径不好看"，是**文件写到没挂载的目录里，容器回收即丢失**——
     * 正好是工作区要解决的问题。
     */
    private static final String WORKSPACE_ROOT = "/home/gem/user-data";

    /**
     * 「这一步没拿到退出码」用的退出码：{@code timeout(1)} 的约定数，框架自己就认它
     * （{@code BaseSandboxFilesystem#read} 拿 124 区分「没跑完」和「命令跑了但读不到文件」）。
     * <p>为什么不给 0：0 = 成功，会把「沙盒没通」「命令还在跑」记成绿色对勾的空输出。
     * 为什么不给 null：框架 {@code delete}/{@code move} 那两处直接对 Integer 拆箱，null 会 NPE。
     */
    public static final int EXIT_NOT_COMPLETED = 124;

    /**
     * 模型那把 {@code execute} 工具传下来的 {@code timeout} 的下界。
     * <p>为什么不设成 30（框架 {@code ShellExecuteTool} schema 里那句 "default: 30"）：低于 30 的数
     * 几乎不是模型算出来的判断，而是随手填的。
     * <p>代价只落在「命令真挂住」那一类：一次 HTTP 读要等满 {@code 60 + EXEC_READ_SLACK} 才拿到
     * 「没跑完」。timeout 本身是上限不是固定 sleep，{@code ls} 传 60 照样秒回。
     * <p>为什么不用 {@code sandbox.commandTimeoutSeconds}（180）那份：那是「不传时」的缺省档，
     * 当下限等于让这个参数只能往上调、模型显式传什么都白传。
     */
    private static final int MIN_TOOL_TIMEOUT_SECONDS = 300;

    /**
     * 把模型工具的 {@code timeout} 钳到 {@link #MIN_TOOL_TIMEOUT_SECONDS}。
     *
     * <p><b>只给框架那两个适配器用</b>（{@link ProvisionerSandbox#exec} /
     * {@link ProvisionerSandboxFilesystem#execute}），不放进 {@link #execute(String, Integer)}：
     * 后者还有三个非模型调用方——工作流代码节点（{@code timeoutSeconds} 可配到 1 秒）、
     * 沙盒运行代码接口、{@code run_code}——在那里钳会把用户显式配的小值悄悄改掉。
     *
     * <p>{@code null} 原样透传：那是框架文件工具（读文件、列目录）那批不带超时的调用，
     * 归 runtime 缺省管，不属于「模型随手填了个小数字」这一类。
     */
    public static Integer floorToolTimeout(Integer timeout) {
        return timeout == null ? null : Math.max(timeout, MIN_TOOL_TIMEOUT_SECONDS);
    }


    /**
     * 把命令包成「先进入工作目录再执行」，并打上进程归属标记。
     * <p><b>cd 只是默认工作目录，不是访问边界</b>：runtime 的 shell 在容器里有完整权限，
     * {@code /etc}、{@code /tmp} 等路径照样可达，只是不在宿主 bind mount 上、容器回收即丢。
     * 真正把访问关在容器里的是 Docker 命名空间，真正把文件留在宿主的是 bind mount——这两层都不是
     * 本类的路径 allowlist。路径围栏只覆盖结构化文件工具（read/write/edit/list/glob/grep/download），
     * 不覆盖 shell 命令内的读写。
     * <p>用 {@code cd ... &&} 而不是 {@code ;}：进不去工作目录时应当**失败**，
     * 而不是继续在 {@code /home/gem} 执行然后把文件丢在没有挂载的地方。
     * <p>用<b>子 shell</b> {@code ( ... )} 而不是花括号组包住原命令：runtime 那条 exec 跑在
     * <b>常驻 shell</b> 里，命令自带的 {@code exit N}（模型写 {@code || exit 1} 很常见，框架
     * {@code write_file} 的旧前置检查也用了它）会把那个 shell 一起退出——于是这一条既拿不到退出码
     * 也拿不到任何输出，还要白等到 runtime 缺省的 120 秒才回「没跑完」。
     * 子 shell 只让 {@code exit} 结束这一次执行，退出码仍是整条命令的退出码。
     * 此外，{@code cd} 与变量赋值出不了这一次执行。
     * <p>标记同样写在子 shell <b>里面</b>（{@code export} 而不是 {@code VAR=x ( ... )}）：
     * 前者出不了子 shell、不会污染常驻 shell 后续命令；后者 bash 直接报
     * {@code syntax error near unexpected token '('}（赋值前缀只允许配简单命令）。
     */
    private static String inWorkspace(String command, String tag) {
        if (command == null || command.isBlank()) return command;
        String head = tag == null ? "" : "export " + PROC_TAG_VAR + "=" + tag + "\n";
        return "cd " + WORKSPACE_ROOT + " && ( " + head + command + "\n)";
    }

    /**
     * 把工作区相对路径解析成容器内绝对路径，口径与 {@link #inWorkspace} 的 cd 对齐。
     *
     * <p><b>为什么必须显式解析</b>：框架的 {@code WorkspacePathNormalizer} 会先把
     * {@code /home/gem/user-data/skills/x.md} 这类绝对路径<b>剥成工作区相对形式</b>
     * （{@code skills/x.md}，剥不动才原样透传），而 shell 端点靠 {@code cd} 兜住相对路径、
     * {@code /v1/file/*} 端点不兜（相对路径直接 {@code not_found}，{@code "."} 落到容器根）。
     * 不经这一层，结构化端点会把每一个工作区相对路径都报成不存在。
     */
    public String workspaceAbsolutePath(String path) {
        String p = path == null ? "" : path.strip();
        if (p.isEmpty() || p.equals(".") || p.equals("./")) {
            return WORKSPACE_ROOT;
        }
        if (p.startsWith("/")) {
            return p;
        }
        String rel = p.startsWith("./") ? p.substring(2) : p;
        return WORKSPACE_ROOT + "/" + rel;
    }

    public ExecuteResponse execute(String command, Integer timeout) {
        ExecuteResponse r = execute(command, timeout, procTag);
        // 到点没跑完是「进程漏在容器里」最常见的一条来路：runtime 只是不再等，命令还活着、端口还占着。
        // 只在这种情形补一次扫描（正常跑完的命令不付这个钱），把「还在跑的是什么」如实告诉模型——
        // 它自己看不见，不知道就会拿同一条命令重跑，然后撞上 address already in use 再来一轮。
        if (r.exitCode() == null && !r.infraError() && procTag != null) {
            String note = survivorNote();
            if (note != null) {
                return new ExecuteResponse(r.output() + "\n" + note, null, r.truncated());
            }
        }
        return r;
    }

    /**
     * 平台自己的维护命令（扫进程表、按标记杀进程）：<b>不打归属标记</b>。
     * <p>打了会自我污染——扫描进程出现在它自己要返回的那份清单里，「后台进程」卡于是永远关不掉。
     */
    public ExecuteResponse executeUntracked(String command, Integer timeout) {
        return execute(command, timeout, null);
    }

    private ExecuteResponse execute(String command, Integer timeout, String tag) {
        try {
            SandboxRuntimeClient client = getClient();
            Duration t = timeout == null ? null : Duration.ofSeconds(timeout);
            SandboxRuntimeClient.SandboxExecResult result = client.execCommand(inWorkspace(command, tag), t, false);
            if (result.notCompleted()) {
                // runtime 到点说的是「这一趟没等到结果」：命令仍在容器里活着，
                // 只是它不再等了。所以这句话必须同时
                // 劝住「当成失败重跑」：重跑等于把同一件事做两遍，还会和活着的那条互相覆盖产物。
                return new ExecuteResponse(notCompletedText(timeout, result.status()), null, false);
            }

            String output = result.output() == null ? "" : result.output();
            Integer exitCode = result.exitCode();
            boolean truncated = false;
            String fullOutput = null;
            byte[] encoded = output.getBytes(StandardCharsets.UTF_8);
            if (encoded.length > maxOutputBytes) {
                fullOutput = output.length() <= MAX_FULL_OUTPUT_CHARS ? output : null;
                output = new String(encoded, 0, maxOutputBytes, StandardCharsets.UTF_8);
                truncated = true;
            }
            return new ExecuteResponse(output, exitCode, truncated, false, fullOutput);
        } catch (RuntimeException exc) {
            // infraError=true：异常来自「连不上/调用沙盒失败」这层，而非命令本身跑失败
            // 退出码留 null（这一步根本没执行，报 1 会被读成「命令跑了、返回 1」）；
            // 语义由下面这句话承担，工具层把 null 统一记成「没跑完」。
            log.warn("[SANDBOX] 执行失败 thread={}: {}", threadId, exc.toString());
            return new ExecuteResponse("沙盒不可达，这条命令没有真正执行（不是命令本身失败，重试这条命令也没用）："
                    + exc, null, false, true);
        }
    }

    /** 等价 {@code execute(command)}（对应框架文件工具那批不带超时的调用：读文件、列目录等）。 */
    public ExecuteResponse execute(String command) {
        return execute(command, null);
    }

    /**
     * 「这一趟没等到结果」这句话（给模型看的，也是工具卡上唯一的解释）。
     *
     * <p>按 runtime 的原词分档：两种到点的原因不同、下一步该怎么走也不同。合成一句
     * 「命令没跑完」的话，模型只能猜，可能把跑成功的命令当成失败重跑。
     */
    private String notCompletedText(Integer timeout, String status) {
        if ("no_change_timeout".equalsIgnoreCase(status)) {
            // timeout 为 null 时是框架文件工具那批不带超时的调用，此时生效的是 runtime 缺省的 120 秒。
            return "命令静默了 " + (timeout == null ? "120" : timeout)
                    + " 秒（一个新字节都没吐），沙盒放弃了等待；这一步没拿到退出码。"
                    + "命令本身仍在容器里继续跑，不是失败、也没被杀掉——别整条重跑，重跑会和还活着的那条互相覆盖产物。"
                    + "要拿到结果：让它边跑边吐进度（python 加 -u、print 后 flush，别用 `| tail`、`| grep` 这类把输出攒到进程结束才吐的管道），"
                    + "或者放到后台跑、再轮询它落盘的产物。";
        }
        if ("running".equalsIgnoreCase(status)) {
            return "命令未在 " + (timeout == null ? "追踪窗口" : timeout + " 秒")
                    + "内跑完，这一步没拿到退出码。命令仍在容器里继续跑（没被杀），别整条重跑。"
                    + "要么把 timeout 传大一点再等它，要么放到后台跑、再轮询它落盘的产物。";
        }
        return "沙盒没等到这条命令的结果（status=" + status + "），这一步没拿到退出码。"
                + "命令可能仍在容器里跑，先查它已经落盘的产物，别急着重跑整条。";
    }

    // ==================== 沙盒内的后台进程（「后台进程」卡的取数口） ====================

    /**
     * 进程归属标记的环境变量名（子进程继承它，扫 {@code /proc} 即可还原归属）。
     */
    public static final String PROC_TAG_VAR = SandboxProcTracker.PROC_TAG_VAR;

    private final SandboxProcTracker procTracker = new SandboxProcTracker(this);

    /**
     * 给一条会话上下文里的 backend 生成进程归属标记。
     *
     * @return null=没有会话上下文（SYSTEM/空 id），这一路起的进程不进「后台进程」清单
     */
    public static String procTagFor(String sessionId) {
        return SandboxProcTracker.procTagFor(sessionId);
    }

    /** 标记里编的会话 id；形状不对返回 null（别人手工塞的标记不当会话用）。 */
    public static String sessionOfProcTag(String tag) {
        return SandboxProcTracker.sessionOfProcTag(tag);
    }

    /** 本 backend 的标记（null=不打标记）。 */
    public String procTag() {
        return procTag;
    }

    /**
     * 扫一遍带标记的存活进程（语义见 {@link SandboxProcTracker#scanProcs}）。
     *
     * @return 行列表；<b>null=没扫成</b>——调用方必须按「读不到」如实报
     */
    public List<String> scanProcs() {
        return procTracker.scanProcs();
    }

    /**
     * 按标记杀掉一棵进程树（语义见 {@link SandboxProcTracker#killByProcTag}）。
     *
     * @return {@code [已杀掉的 pid 数, 仍幸存的 pid 数]}；null=标记形状不合法或通道没做成
     */
    public int[] killByProcTag(String tag) {
        return procTracker.killByProcTag(tag);
    }

    /** 命令超时后补一句实话：这一条在容器里留下了什么还活着。 */
    private String survivorNote() {
        return procTracker.survivorNote();
    }

    /** 命令超时缺省档（流式执行用；与 provider 下发值同源）。 */
    int commandTimeoutSeconds() {
        return commandTimeoutSeconds;
    }

    /** 单次输出上限（流式执行截断用；与 provider 下发值同源）。 */
    int maxOutputBytes() {
        return maxOutputBytes;
    }

    // ==================== 流式执行（实时输出） ====================

    private final SandboxStreamingExecutor streamingExecutor = new SandboxStreamingExecutor(this);

    /**
     * 流式执行（语义与镜像边界见 {@link SandboxStreamingExecutor}）：命令在沙盒内后台脱离运行，
     * 按行轮询 log 追增量、每片经 {@code outputListener} 实时回调，返回值仍是完整 ExecuteResponse。
     */
    public ExecuteResponse executeStreaming(String command, Integer timeout,
                                            java.util.function.Consumer<String> outputListener) {
        return streamingExecutor.executeStreaming(command, timeout, outputListener);
    }

    // ==================== 列目录 ====================

    @Override
    public LsResult ls(String dir) {
        String normalized;
        try {
            normalized = normalizePath(dir);
        } catch (RuntimeException exc) {
            return new LsResult("Invalid path '" + dir + "': " + exc.getMessage(), null);
        }
        if (!canListPath(normalized)) {
            return new LsResult(SandboxPathRules.permissionError("read", normalized), null);
        }
        try {
            SandboxRuntimeClient client = getClient();
            SandboxRuntimeClient.SandboxListPathResult result = client.listPath(normalized, false, true);
            List<SandboxRuntimeClient.SandboxFileEntry> entries =
                    result.files() == null ? List.of() : result.files();
            List<FsEntry> infos = new ArrayList<>();
            for (SandboxRuntimeClient.SandboxFileEntry entry : entries) {
                infos.add(new FsEntry(entry.path(), entry.isDirectory(), entry.size()));
            }
            return new LsResult(null, SandboxPathRules.filterReadableInfos(infos, this::canListPath));
        } catch (RuntimeException exc) {
            String message = exc.getMessage() == null ? "Failed to list '" + dir + "'" : exc.getMessage();
            return new LsResult(message, null);
        }
    }

    // ==================== 写 / 编辑 ====================

    private void ensureParentDirectory(String file_path) {
        String rel = file_path.substring(userDataRoot.length()).replaceAll("^/+", "");
        String[] allParts = rel.split("/");
        if (allParts.length <= 1) {
            return;
        }
        String[] parentParts = java.util.Arrays.copyOf(allParts, allParts.length - 1);
        ExecuteResponse result = execute(SandboxFileScripts.ensureParentCommand(userDataRoot, parentParts));
        if (result.exitCode() != null && result.exitCode() != 0) {
            throw new PermissionError(result.output() == null || result.output().isEmpty()
                    ? file_path : result.output());
        }
    }

    /**
     * 写入文本文件：不存在则创建，已存在则<b>整体替换</b>（create-or-overwrite）。
     *
     * <p>这是对移植源的一处语义校正：原先的 create-only（「File ... already exists」报错）会让模型
     * 「整文件重写」退化为 edit_file 全量贴原文、或 execute rm 后重写，白耗轮次且易失败；
     * deepagents 上游 issue #3731 同题，现行 write_file 已定为「Creates the file if it does not
     * exist; replaces it entirely if it does」，此处对齐。局部修改仍由工具描述与手册引导走
     * {@link #edit}。
     */
    public WriteResult write(String file_path, String content) {
        String normalized;
        try {
            normalized = normalizePath(file_path);
        } catch (RuntimeException exc) {
            return new WriteResult("Error: Invalid path '" + file_path + "': " + exc.getMessage(), null);
        }
        if (!canWritePath(normalized)) {
            return new WriteResult("Error: " + SandboxPathRules.permissionError("write", normalized), null);
        }
        if (content == null || !(content instanceof String)) {
            return new WriteResult(
                    "Error: write() only supports text content; use upload_files() for binary data", null);
        }
        try {
            ensureParentDirectory(normalized);
            SandboxRuntimeClient client = getClient();
            SandboxRuntimeClient.SandboxWriteResult result = client.writeFile(normalized, content);
            if (!result.success()) {
                return new WriteResult(
                        result.message() != null ? result.message() : "Failed to write file '" + file_path + "'",
                        null);
            }
        } catch (RuntimeException exc) {
            return new WriteResult(
                    exc.getMessage() != null ? exc.getMessage() : "Failed to write file '" + file_path + "'", null);
        }
        return new WriteResult(null, normalized);
    }

    /**
     * 引擎内部文件放置（覆盖语义，不受 user-data 可写根限制）——供 WorkflowEngine code 节点放置
     * 执行脚本与上游数据注入文件（容器本地 /tmp）。
     *
     * <p>与 {@link #write(String, String)} 的关键差异是<b>刻意的</b>：write() 的 user-data 守卫是用户
     * 工具面（write_file）的产品语义——「用户文件进 user-data 目录」；而沙盒 execute 本就持完整
     * shell 权限，对引擎内部 /tmp 放置套这个守卫不会更安全，只会把失败伪装成执行期的
     * {@code can't open file}（exit=2）；
     * 失败直接抛异常（fail-loud）：引擎写入是执行的前置条件，静默失败会把错误推迟到执行期，
     * 排查成本远高于在写入点报错。
     */
    public void putFile(String file, String content) {
        String normalized = normalizePath(file);
        ensureParentDirectory(normalized);
        SandboxRuntimeClient client = getClient();
        SandboxRuntimeClient.SandboxWriteResult result = client.writeFile(normalized, content);
        if (!result.success()) {
            throw new RuntimeException("putFile failed for '" + file + "': "
                    + (result.message() == null ? "unknown error" : result.message()));
        }
    }

    public EditResult edit(String file_path, String oldString, String newString, boolean replaceAll) {
        String normalized;
        try {
            normalized = normalizePath(file_path);
        } catch (RuntimeException exc) {
            return new EditResult("Error: Invalid path '" + file_path + "': " + exc.getMessage(), null, null);
        }
        if (!canWritePath(normalized)) {
            return new EditResult("Error: " + SandboxPathRules.permissionError("write", normalized), null, null);
        }
        String text;
        try {
            text = new String(readBinary(normalized), StandardCharsets.UTF_8);
        } catch (RuntimeException ignore) {
            return new EditResult("Error: File '" + file_path + "' not found", null, null);
        }
        int count = countOccurrences(text, oldString);
        if (count == 0) {
            return new EditResult("Error: String not found in file: '" + oldString + "'", null, null);
        }
        if (count > 1 && !replaceAll) {
            return new EditResult(
                    "Error: String '" + oldString + "' appears multiple times. "
                            + "Use replace_all=True to replace all occurrences.",
                    null, null);
        }
        String replaceMode = replaceAll ? "ALL" : "FIRST";
        try {
            SandboxRuntimeClient client = getClient();
            SandboxRuntimeClient.SandboxWriteResult result = client.strReplaceEditor(
                    "str_replace", normalized, oldString, newString, replaceMode);
            if (!result.success()) {
                return new EditResult(
                        result.message() != null ? result.message() : "Error editing file '" + file_path + "'",
                        null, null);
            }
        } catch (RuntimeException exc) {
            return new EditResult("Error editing file: " + exc, null, null);
        }
        return new EditResult(null, normalized, replaceAll ? count : 1);
    }

    private static int countOccurrences(String text, String needle) {
        if (needle.isEmpty()) {
            return 0;
        }
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    // ==================== grep / glob ====================

    public GrepResult grep(String pattern, String path, String glob, Integer maxCount) {
        String normalized;
        try {
            normalized = normalizePath(path == null ? "/" : path);
        } catch (RuntimeException exc) {
            return new GrepResult(null, "Invalid path '" + (path == null ? "/" : path) + "': " + exc.getMessage(), false);
        }
        List<String> searchPaths = readableSearchPaths(normalized);
        if (searchPaths.isEmpty()) {
            return new GrepResult(null, SandboxPathRules.permissionError("read", normalized), false);
        }
        List<GrepMatch> matches = new ArrayList<>();
        boolean truncated = false;
        for (String searchPath : searchPaths) {
            Integer remaining = null;
            if (maxCount != null) {
                remaining = Math.max(maxCount - matches.size(), 0);
                if (remaining == 0) {
                    truncated = true;
                    break;
                }
            }
            GrepResult part = superGrep(pattern, searchPath, glob, remaining);
            if (part.error() != null) {
                return part;
            }
            matches.addAll(part.matches());
            truncated = truncated || part.truncated();
        }
        if (maxCount != null && matches.size() > maxCount) {
            matches = matches.subList(0, maxCount);
            truncated = true;
        }
        return new GrepResult(SandboxPathRules.filterReadableMatches(matches, this::canReadPath), null, truncated);
    }

    /** 进程内 grep 实现（对应 deepagents 基类 grep；能力差异见类注释）。测试可覆写。 */
    protected GrepResult superGrep(String pattern, String path, String glob, Integer maxCount) {
        SandboxRuntimeClient client = getClient();
        String g = glob != null && !glob.isEmpty() ? glob : "**/*";
        SandboxRuntimeClient.SandboxFindFilesResult fr = client.findFiles(path, g);
        List<String> files = fr.files() == null ? List.of() : fr.files();
        List<GrepMatch> matches = new ArrayList<>();
        Pattern p = Pattern.compile(Pattern.quote(pattern));
        int count = 0;
        boolean truncated = false;
        for (String f : files) {
            if (maxCount != null && count >= maxCount) {
                truncated = true;
                break;
            }
            byte[] content;
            try {
                content = readBinary(f, 0, null);
            } catch (RuntimeException ignore) {
                continue;
            }
            String text;
            try {
                text = new String(content, StandardCharsets.UTF_8);
            } catch (RuntimeException ignore) {
                continue;
            }
            String[] lines = text.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (maxCount != null && count >= maxCount) {
                    truncated = true;
                    break;
                }
                if (p.matcher(lines[i]).find()) {
                    matches.add(new GrepMatch(f, i + 1, lines[i]));
                    count++;
                }
            }
        }
        return new GrepResult(matches, null, truncated);
    }

    public GlobResult glob(String pattern, String path) {
        String normalized;
        try {
            normalized = normalizePath(path);
        } catch (RuntimeException exc) {
            return new GlobResult(null, "Invalid path '" + path + "': " + exc.getMessage());
        }
        if (SandboxPathRules.containsTraversal(pattern)) {
            return new GlobResult(null, "Invalid glob pattern: path traversal is not allowed");
        }
        List<String> searchPaths = readableSearchPaths(normalized);
        if (searchPaths.isEmpty()) {
            return new GlobResult(null, SandboxPathRules.permissionError("read", normalized));
        }
        List<FsEntry> infos = new ArrayList<>();
        for (String searchPath : searchPaths) {
            SandboxRuntimeClient client = getClient();
            SandboxRuntimeClient.SandboxFindFilesResult result =
                    client.findFiles(searchPath, SandboxPathRules.globForSearchRoot(pattern, searchPath));
            if (result.files() != null) {
                for (String file : result.files()) {
                    infos.add(new FsEntry(file, false, null));
                }
            }
        }
        infos = SandboxPathRules.filterReadableInfos(infos, this::canListPath);
        infos.sort((a, b) -> a.path.compareTo(b.path));
        List<GlobMatch> matches = new ArrayList<>();
        for (FsEntry e : infos) {
            matches.add(new GlobMatch(e.path));
        }
        return new GlobResult(matches, null);
    }


    // ==================== 上传 / 下载 ====================

    public List<FileUploadResponse> uploadFiles(List<Map.Entry<String, byte[]>> files) {
        List<FileUploadResponse> responses = new ArrayList<>();
        for (Map.Entry<String, byte[]> entry : files) {
            String path = entry.getKey();
            byte[] content = entry.getValue();
            try {
                String normalized = normalizePath(path);
                if (!canWritePath(normalized)) {
                    responses.add(new FileUploadResponse(normalized, "permission_denied"));
                    continue;
                }
                ensureParentDirectory(normalized);
                SandboxRuntimeClient client = getClient();
                SandboxRuntimeClient.SandboxWriteResult result = client.writeFile(
                        normalized, Base64.getEncoder().encodeToString(content), "base64");
                if (!result.success()) {
                    throw new RuntimeException(result.message() != null ? result.message() : "Upload failed");
                }
                responses.add(new FileUploadResponse(normalized, null));
            } catch (PermissionError exc) {
                responses.add(new FileUploadResponse(path, "permission_denied"));
            } catch (IsADirectoryError exc) {
                responses.add(new FileUploadResponse(path, "is_directory"));
            } catch (FileNotFoundError exc) {
                responses.add(new FileUploadResponse(path, "file_not_found"));
            } catch (RuntimeException exc) {
                responses.add(new FileUploadResponse(path, "invalid_path"));
            }
        }
        return responses;
    }

    @Override
    public List<DownloadResult> downloadFiles(List<String> paths) {
        List<DownloadResult> responses = new ArrayList<>();
        for (String path : paths) {
            try {
                String normalized = normalizePath(path);
                if (!canReadPath(normalized)) {
                    responses.add(new DownloadResult("permission_denied", null));
                    continue;
                }
                SandboxRuntimeClient client = getClient();
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                for (byte[] chunk : client.downloadFile(normalized, Duration.ofSeconds(commandTimeoutSeconds))) {
                    buf.writeBytes(chunk);
                }
                responses.add(new DownloadResult(null, buf.toByteArray()));
            } catch (IllegalArgumentException exc) {
                responses.add(new DownloadResult("invalid_path", null));
            } catch (RuntimeException exc) {
                if (SandboxPathRules.isMissingFileError(exc)) {
                    responses.add(new DownloadResult("file_not_found", null));
                } else {
                    responses.add(new DownloadResult("read_failed: " + exc, null));
                }
            }
        }
        return responses;
    }

    // ==================== 授权路径安全操作 ====================

    private final SandboxAuthorizedFiles authorizedFiles = new SandboxAuthorizedFiles(this);

    /** 授权根下的普通文件是否存在（语义见 {@link SandboxAuthorizedFiles#regularFileExists}）。 */
    public boolean regularFileExists(String path) {
        return authorizedFiles.regularFileExists(path);
    }

    /** 下载授权根内的文件到本地路径，返回实际字节数。 */
    public int downloadAuthorizedFileToPath(String path, String targetPath, int maxBytes) {
        return authorizedFiles.download(path, targetPath, maxBytes);
    }

    /** 从本地文件上传到授权根内的路径。 */
    public void uploadAuthorizedFileFromPath(String path, String sourcePath) {
        authorizedFiles.upload(path, sourcePath);
    }

    /** 列授权根下的目录。 */
    public List<Map<String, Object>> listAuthorizedDirectory(String path, String root) {
        return authorizedFiles.listDirectory(path, root);
    }

    /** 在授权根下建一层目录，返回新目录绝对路径。 */
    public String createAuthorizedDirectory(String parentPath, String name, String root) {
        return authorizedFiles.createDirectory(parentPath, name, root);
    }

    /** 删除授权根下的路径（不许删根自身）。 */
    public void deleteAuthorizedPath(String path, String root) {
        authorizedFiles.delete(path, root);
    }

    // ---- 授权文件搬运的宿主出口（供 SandboxAuthorizedFiles 使用）----

    boolean canReadPathForAuthorized(String normalized) {
        return canReadPath(normalized);
    }

    List<String> readableRootsForAuthorized() {
        return readableRoots();
    }

    String userDataRootForAuthorized() {
        return userDataRoot;
    }

    int commandTimeoutSecondsForAuthorized() {
        return commandTimeoutSeconds;
    }

    // ==================== 结果 DTO ====================

    /** 读结果（对应 deepagents ReadResult 字段子集）。 */
    public static final class ReadResult {
        public final String error;
        public final boolean noLinesRequested;
        public final FileData fileData;
        public final int startLine;
        public final int endLine;
        public final int nextOffset;
        public final Integer totalLines;

        public ReadResult(String error, boolean noLinesRequested, FileData fileData,
                int startLine, int endLine, int nextOffset, Integer totalLines) {
            this.error = error;
            this.noLinesRequested = noLinesRequested;
            this.fileData = fileData;
            this.startLine = startLine;
            this.endLine = endLine;
            this.nextOffset = nextOffset;
            this.totalLines = totalLines;
        }

        public static ReadResult errorOf(String error) {
            return new ReadResult(error, false, null, 0, 0, 0, null);
        }

        public static ReadResult noLinesRequested() {
            return new ReadResult(null, true, null, 0, 0, 0, null);
        }
    }

    /** 文件内容载荷（对应 file_data 的 content / encoding）。 */
    public static final class FileData {
        public final String content;
        public final String encoding;

        public FileData(String content, String encoding) {
            this.content = content;
            this.encoding = encoding;
        }
    }

    /** 写结果（对应 WriteResult）。 */
    public static final class WriteResult {
        public final String error;
        public final String path;

        public WriteResult(String error, String path) {
            this.error = error;
            this.path = path;
        }
    }

    /** 编辑结果（对应 EditResult）。 */
    public static final class EditResult {
        public final String error;
        public final String path;
        public final Integer occurrences;

        public EditResult(String error, String path, Integer occurrences) {
            this.error = error;
            this.path = path;
            this.occurrences = occurrences;
        }
    }

    /** grep 匹配（对应 GrepMatch）。 */
    public static final class GrepMatch {
        public final String path;
        public final int line;
        public final String text;

        public GrepMatch(String path, int line, String text) {
            this.path = path;
            this.line = line;
            this.text = text;
        }
    }

    /** grep 结果（对应 GrepResult）。 */
    public static final class GrepResult {
        public final List<GrepMatch> matches;
        public final String error;
        public final boolean truncated;

        public GrepResult(List<GrepMatch> matches, String error, boolean truncated) {
            this.matches = matches;
            this.error = error;
            this.truncated = truncated;
        }

        public List<GrepMatch> matches() {
            return matches;
        }

        public String error() {
            return error;
        }

        public boolean truncated() {
            return truncated;
        }
    }

    /** glob 匹配（对应 find_files 返回的 {"path": ...}）。 */
    public static final class GlobMatch {
        public final String path;

        public GlobMatch(String path) {
            this.path = path;
        }
    }

    /** glob 结果（对应 GlobResult）。 */
    public static final class GlobResult {
        public final List<GlobMatch> matches;
        public final String error;

        public GlobResult(List<GlobMatch> matches, String error) {
            this.matches = matches;
            this.error = error;
        }
    }

    /** 执行结果（对应 ExecuteResponse）。 */
    public static final class ExecuteResponse {
        public final String output;
        public final Integer exitCode;
        public final boolean truncated;
        /**
         * 砍<b>之前</b>的整份输出；没截断、或全文超过 {@code MAX_FULL_OUTPUT_CHARS} 时为 null。
         * <p>{@link #output} 的口径历来不变（问答卡片与工作流节点都靠 {@code maxOutputBytes} 这道帽控体积），
         * 这个字段只是把本来已经生成过的那份整文本多带一个引用出来，供上层落盘留存——
         * 否则留存钩子只能拿到砍过的那份，「查看完整输出」读回来会是残缺。
         */
        public final String fullOutput;
        /**
         * 本次失败是「基础设施故障」而非「命令本身执行失败」：连接不上沙盒 / 鉴权被拒 /
         * provisioner 不可达等。两者的区别在退出码上：命令真跑了就带真退出码，
         * 根本没跑成则退出码为 null（配合 output 里那句「沙盒不可达」）。
         * <p>语义完全不同——前者重试与改命令都无意义（要让运维把 provisioner 拉起来），
         * 后者是正常的业务结果（命令跑了、退出码非 0，模型据此调整即可）。
         * <p>工具层据此把记录状态记成 error 而非 done，失败在聊天区一眼可见（否则失败轮
         * 会显示成绿色对勾的"成功"，排查时极难发现沙盒压根没通）。
         */
        public final boolean infraError;

        public ExecuteResponse(String output, Integer exitCode, boolean truncated) {
            this(output, exitCode, truncated, false);
        }

        public ExecuteResponse(String output, Integer exitCode, boolean truncated, boolean infraError) {
            this(output, exitCode, truncated, infraError, null);
        }

        public ExecuteResponse(String output, Integer exitCode, boolean truncated, boolean infraError,
                              String fullOutput) {
            this.output = output;
            this.exitCode = exitCode;
            this.truncated = truncated;
            this.infraError = infraError;
            this.fullOutput = fullOutput;
        }

        public String output() {
            return output;
        }

        public String fullOutput() {
            return fullOutput;
        }

        public Integer exitCode() {
            return exitCode;
        }

        public boolean truncated() {
            return truncated;
        }

        public boolean infraError() {
            return infraError;
        }
    }

    /** 上传结果（对应 FileUploadResponse）。 */
    public static final class FileUploadResponse {
        public final String path;
        public final String error;

        public FileUploadResponse(String path, String error) {
            this.path = path;
            this.error = error;
        }
    }
}
