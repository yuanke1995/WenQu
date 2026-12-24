package com.wenqu.ai.sandbox;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
    /** 权限档位 danger-full-access：true 时写类工具不再限定在沙盒根目录内（见 writableRoots）；按调用现取 */
    private final java.util.function.Supplier<Boolean> unrestrictedWrites;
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
        this(provider, threadId, uid, workdirPath, createIfMissing, inheritEnv,
                () -> unrestrictedWrites, procTag);
    }

    public ProvisionerSandboxBackend(
            ProvisionerSandboxProvider provider,
            String threadId,
            String uid,
            String workdirPath,
            boolean createIfMissing,
            boolean inheritEnv,
            java.util.function.Supplier<Boolean> unrestrictedWrites,
            String procTag) {
        this.provider = provider;
        this.unrestrictedWrites = java.util.Objects.requireNonNull(unrestrictedWrites,
                "unrestrictedWrites is required");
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



    List<String> readableRoots() {
        return List.of(userDataRoot);
    }

    private List<String> writableRoots() {
        // 全自主档放开到容器根：/home/gem 之下的其它目录（~/.cache、pip 的 site-packages 等）
        // 也在同一个会话级容器里，不是别人碰得到的目录
        return Boolean.TRUE.equals(unrestrictedWrites.get()) ? List.of("/") : List.of(userDataRoot);
    }

    boolean canReadPath(String path) {
        for (String root : readableRoots()) {
            if (isSameOrChild(path, root)) {
                return true;
            }
        }
        return false;
    }

    boolean canListPath(String path) {
        for (String root : readableRoots()) {
            if (pathOverlapsRoot(path, root)) {
                return true;
            }
        }
        return false;
    }

    boolean canWritePath(String path) {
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

    List<String> readableSearchPaths(String path) {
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

    private ProvisionerSandboxClientFactory.ConnectionSpec connectionSpec() {
        return new ProvisionerSandboxClientFactory.ConnectionSpec(overrideConnection, provider,
                threadId, uid, createIfMissing, inheritEnv, workdirPath);
    }

    SandboxConnection getConnection() {
        return ProvisionerSandboxClientFactory.getConnection(connectionSpec());
    }

    SandboxRuntimeClient getClient() {
        return ProvisionerSandboxClientFactory.getClient(overrideClient, connectionSpec(), commandTimeoutSeconds);
    }

    /** 构造沙盒 runtime 远程 client（对应 _build_client / _build_async_client）。 */
    SandboxRuntimeClient buildClient(String sandboxUrl) {
        return ProvisionerSandboxClientFactory.buildClient(sandboxUrl, provider.token(), commandTimeoutSeconds);
    }

    String userDataRoot() {
        return userDataRoot;
    }

    String threadId() {
        return threadId;
    }

    /** 显式确保本实例 sandbox 已创建并返回稳定 ID（对应 ensure_available）。 */
    public String ensureAvailable() {
        getClient();
        return id();
    }

    // ==================== 读 ====================

    private final SandboxFileReader fileReader = new SandboxFileReader(this);

    /** 文本/图片读取（语义见 {@link SandboxFileReader}）。 */
    public ReadResult read(String filePath) {
        return fileReader.read(filePath);
    }

    /** 带行窗口的读取（offset 0-based，limit 行数；limit≤0 = 明确要求 0 行）。 */
    public ReadResult read(String filePath, int offset, Integer limit) {
        return fileReader.read(filePath, offset, limit);
    }

    // ==================== 执行 ====================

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
    static String inWorkspace(String command, String tag) {
        if (command == null || command.isBlank()){ return command; }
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
        return ProvisionerSandboxCommandOps.execute(this, command, timeout, tag);
    }

    /** 等价 {@code execute(command)}（对应框架文件工具那批不带超时的调用：读文件、列目录等）。 */
    public ExecuteResponse execute(String command) {
        return execute(command, null);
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
        return ProvisionerSandboxFileTransfer.ls(this, dir);
    }

    // ==================== 写 / 编辑 ====================

    /**
     * 写入文本文件：不存在则创建，已存在则<b>整体替换</b>（create-or-overwrite）。
     *
     * <p>这是对移植源的一处语义校正：原先的 create-only（「File ... already exists」报错）会让模型
     * 「整文件重写」退化为 edit_file 全量贴原文、或 execute rm 后重写，白耗轮次且易失败；
     * deepagents 上游 issue #3731 同题，现行 write_file 已定为「Creates the file if it does not
     * exist; replaces it entirely if it does」，此处对齐。局部修改仍由工具描述与手册引导走
     * {@link #edit}。
     */
    public WriteResult write(String filePath, String content) {
        return ProvisionerSandboxFileEditor.write(this, filePath, content);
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
        ProvisionerSandboxFileEditor.putFile(this, file, content);
    }

    public EditResult edit(String filePath, String oldString, String newString, boolean replaceAll) {
        return ProvisionerSandboxFileEditor.edit(this, filePath, oldString, newString, replaceAll);
    }

    // ==================== grep / glob ====================

    public GrepResult grep(String pattern, String path, String glob, Integer maxCount) {
        return ProvisionerSandboxSearch.grep(this, pattern, path, glob, maxCount);
    }

    /** 进程内 grep 实现（对应 deepagents 基类 grep；能力差异见类注释）。测试可覆写。 */
    protected GrepResult superGrep(String pattern, String path, String glob, Integer maxCount) {
        return ProvisionerSandboxSearch.superGrep(this, pattern, path, glob, maxCount);
    }

    public GlobResult glob(String pattern, String path) {
        return ProvisionerSandboxSearch.glob(this, pattern, path);
    }

    // ==================== 上传 / 下载 ====================

    public List<FileUploadResponse> uploadFiles(List<Map.Entry<String, byte[]>> files) {
        return ProvisionerSandboxFileTransfer.uploadFiles(this, files);
    }

    @Override
    public List<DownloadResult> downloadFiles(List<String> paths) {
        return ProvisionerSandboxFileTransfer.downloadFiles(this, paths);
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
