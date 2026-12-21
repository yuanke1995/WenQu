package com.wenqu.ai.sandbox;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 沙盒授权文件搬运用的 Python 脚本生成与输出解析（集中在 {@link ProvisionerSandboxBackend}
 * 之外的纯函数，避免那个类继续膨胀）。
 *
 * <p>脚本都以「根目录 fd + 逐级 O_NOFOLLOW 打开」的方式钉死在授权根内，不信任模型给的
 * 相对路径里的符号链接。输出以固定前缀行回传，解析只认该前缀，混在 stdout 的其它内容一律忽略。
 */
final class SandboxFileScripts {

    private SandboxFileScripts() {}

    private static String partsTuple(String[] parts) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < parts.length; i++) {
            if (i > 0){ sb.append(", "); }
            sb.append("'").append(parts[i]).append("'");
        }
        return sb.append(")").toString();
    }

    private static String runBase64(String script) {
        String encoded = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_8));
        return "python3 -c \"import base64;exec(base64.b64decode('" + encoded + "'))\"";
    }

    /** 受控快照：逐级 O_NOFOLLOW 打开到源文件，边读边算 SHA-256，超过上限即失败。 */
    static String snapshotCommand(String root, String[] relativeParts, String exportPath, int maxBytes) {
        return runBase64("import hashlib\n"
                + "import os\n"
                + "import stat\n\n"
                + "root = '" + root + "'\n"
                + "parts = " + partsTuple(relativeParts) + "\n"
                + "export_path = '" + exportPath + "'\n"
                + "max_bytes = " + maxBytes + "\n"
                + "directory_fd = None\n"
                + "source_fd = None\n"
                + "target_fd = None\n"
                + "try:\n"
                + "    directory_fd = os.open(root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)\n"
                + "    for part in parts[:-1]:\n"

                                + "        child_fd = os.open(part, os.O_RDONLY"
                                        + " | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=directory_fd)\n"
                + "        os.close(directory_fd)\n"
                + "        directory_fd = child_fd\n"
                + "    source_fd = os.open(parts[-1], os.O_RDONLY | os.O_NOFOLLOW, dir_fd=directory_fd)\n"
                + "    source_mode = os.fstat(source_fd).st_mode\n"
                + "    if stat.S_ISDIR(source_mode):\n"
                + "        raise IsADirectoryError('source is a directory')\n"
                + "    if not stat.S_ISREG(source_mode):\n"
                + "        raise PermissionError('source is not regular')\n"
                + "    target_fd = os.open(export_path, os.O_WRONLY | os.O_CREAT | os.O_EXCL |"
                        + " os.O_NOFOLLOW, 0o600)\n"
                + "    size = 0\n"
                + "    digest = hashlib.sha256()\n"
                + "    while True:\n"
                + "        chunk = os.read(source_fd, 1048576)\n"
                + "        if not chunk:\n"
                + "            break\n"
                + "        size += len(chunk)\n"
                + "        if size > max_bytes:\n"
                + "            raise OverflowError('file exceeds transfer limit')\n"
                + "        digest.update(chunk)\n"
                + "        offset = 0\n"
                + "        while offset < len(chunk):\n"
                + "            offset += os.write(target_fd, chunk[offset:])\n"
                + "    os.close(target_fd)\n"
                + "    target_fd = None\n"
                + "    print(f'YUXI_FILE_SNAPSHOT {size} {digest.hexdigest()}')\n"
                + "except Exception:\n"
                + "    if target_fd is not None:\n"
                + "        os.close(target_fd)\n"
                + "    try:\n"
                + "        os.unlink(export_path)\n"
                + "    except FileNotFoundError:\n"
                + "        pass\n"
                + "    raise\n"
                + "finally:\n"
                + "    if source_fd is not None:\n"
                + "        os.close(source_fd)\n"
                + "    if directory_fd is not None:\n"
                + "        os.close(directory_fd)\n");
    }

    /** 快照落盘后独立读一次元数据（快照脚本没打出前缀行时才用）。 */
    static String metadataCommand(String exportPath) {
        return "python3 -c \"import base64,hashlib,os,stat; "
                + "p=base64.b64decode('"
                + Base64.getEncoder().encodeToString(exportPath.getBytes(StandardCharsets.UTF_8))
                + "').decode(); "
                + "fd=os.open(p,os.O_RDONLY|os.O_NOFOLLOW); st=os.fstat(fd); "
                + "(_ for _ in ()).throw(PermissionError()) if not stat.S_ISREG(st.st_mode) else None; "
                + "digest=hashlib.sha256(); "
                + "size=sum((digest.update(chunk) or len(chunk)) "
                + "for chunk in iter(lambda:os.read(fd,1048576),b'')); "
                + "os.close(fd); "
                + "print(f'YUXI_FILE_SNAPSHOT {size} {digest.hexdigest()}')\"";
    }

    static String firstSnapshotLine(String output) {
        return firstLineWithPrefix(output, "YUXI_FILE_SNAPSHOT ");
    }

    /** 受控上传：临时文件写入授权根后原子改名，路径中每一级 O_NOFOLLOW。 */
    static String uploadCommand(String root, String[] relativeParts, String exportPath) {
        return runBase64("import os\n"
                + "import stat\n\n"
                + "root = '" + root + "'\n"
                + "parts = " + partsTuple(relativeParts) + "\n"
                + "source_path = '" + exportPath + "'\n"
                + "temp_name = '.yuxi-write-" + UUID.randomUUID().toString().replace("-", "") + "'\n"
                + "directory_fd = None\n"
                + "source_fd = None\n"
                + "target_fd = None\n"
                + "try:\n"
                + "    directory_fd = os.open(root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)\n"
                + "    for part in parts[:-1]:\n"
                + "        try:\n"
                + "            os.mkdir(part, 0o755, dir_fd=directory_fd)\n"
                + "        except FileExistsError:\n"
                + "            pass\n"

                                + "        child_fd = os.open(part, os.O_RDONLY"
                                        + " | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=directory_fd)\n"
                + "        os.close(directory_fd)\n"
                + "        directory_fd = child_fd\n"
                + "    source_fd = os.open(source_path, os.O_RDONLY | os.O_NOFOLLOW)\n"
                + "    if not stat.S_ISREG(os.fstat(source_fd).st_mode):\n"
                + "        raise ValueError('upload source is not regular')\n"

                                + "    target_fd = os.open(temp_name,"

                                                + " os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o644, "
                                                + "dir_fd=directory_fd)\n"
                + "    while True:\n"
                + "        chunk = os.read(source_fd, 1048576)\n"
                + "        if not chunk:\n"
                + "            break\n"
                + "        offset = 0\n"
                + "        while offset < len(chunk):\n"
                + "            offset += os.write(target_fd, chunk[offset:])\n"
                + "    os.close(target_fd)\n"
                + "    target_fd = None\n"
                + "    os.rename(temp_name, parts[-1], src_dir_fd=directory_fd, dst_dir_fd=directory_fd)\n"
                + "finally:\n"
                + "    if target_fd is not None:\n"
                + "        os.close(target_fd)\n"
                + "    if source_fd is not None:\n"
                + "        os.close(source_fd)\n"
                + "    if directory_fd is not None:\n"
                + "        try:\n"
                + "            os.unlink(temp_name, dir_fd=directory_fd)\n"
                + "        except FileNotFoundError:\n"
                + "            pass\n"
                + "        os.close(directory_fd)\n"
                + "    try:\n"
                + "        os.unlink(source_path)\n"
                + "    except FileNotFoundError:\n"
                + "        pass\n");
    }

    /** 受控目录列表：只列普通文件/目录，结果 JSON 用 base64 前缀行回传。 */
    static String listCommand(String root, String[] relativeParts) {
        return runBase64("import base64\n"
                + "import json\n"
                + "import os\n"
                + "import stat\n\n"
                + "root = '" + root + "'\n"
                + "parts = " + partsTuple(relativeParts) + "\n"
                + "directory_fd = os.open(root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)\n"
                + "try:\n"
                + "    for part in parts:\n"

                                + "        child_fd = os.open(part, os.O_RDONLY"
                                        + " | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=directory_fd)\n"
                + "        os.close(directory_fd)\n"
                + "        directory_fd = child_fd\n"
                + "    entries = []\n"
                + "    for name in sorted(os.listdir(directory_fd), key=str.lower):\n"
                + "        item_stat = os.stat(name, dir_fd=directory_fd, follow_symlinks=False)\n"
                + "        if not (stat.S_ISDIR(item_stat.st_mode) or stat.S_ISREG(item_stat.st_mode)):\n"
                + "            continue\n"
                + "        entries.append({\n"
                + "            'name': name,\n"
                + "            'is_dir': stat.S_ISDIR(item_stat.st_mode),\n"
                + "            'size': 0 if stat.S_ISDIR(item_stat.st_mode) else item_stat.st_size,\n"
                + "            'modified_at': item_stat.st_mtime,\n"
                + "        })\n"
                + "    print('YUXI_SAFE_LIST ' + base64.b64encode(json.dumps(entries).encode()).decode())\n"
                + "finally:\n"
                + "    os.close(directory_fd)\n");
    }

    static String firstSafeListLine(String output) {
        return firstLineWithPrefix(output, "YUXI_SAFE_LIST ");
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> parseSafeList(String payload) {
        byte[] decoded = Base64.getDecoder().decode(payload);
        Object parsed = com.alibaba.fastjson2.JSON.parse(new String(decoded, StandardCharsets.UTF_8));
        if (parsed instanceof List<?> list) {
            return (List<Map<String, Object>>) list;
        }
        return List.of();
    }

    /** 建父目录（写入前）：从授权根逐级 mkdir + O_NOFOLLOW 打开，已有目录视为成功。 */
    static String ensureParentCommand(String root, String[] parentParts) {
        return runBase64("import os\n\n"
                + "directory_fd = os.open('" + root + "', os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)\n"
                + "try:\n"
                + "    for part in " + partsTuple(parentParts) + ":\n"
                + "        try:\n"
                + "            os.mkdir(part, 0o755, dir_fd=directory_fd)\n"
                + "        except FileExistsError:\n"
                + "            pass\n"

                                + "        child_fd = os.open(part, os.O_RDONLY"
                                        + " | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=directory_fd)\n"
                + "        os.close(directory_fd)\n"
                + "        directory_fd = child_fd\n"
                + "finally:\n"
                + "    os.close(directory_fd)\n");
    }

    /** 受控建目录：父路径逐级 O_NOFOLLOW，末级 mkdir 不覆盖已有项。 */
    static String mkdirCommand(String root, String[] relativeParts, String name) {
        return runBase64("import os\n"
                + "root = '" + root + "'\n"
                + "parts = " + partsTuple(relativeParts) + "\n"
                + "name = '" + name + "'\n"
                + "directory_fd = os.open(root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)\n"
                + "try:\n"
                + "    for part in parts:\n"

                                + "        child_fd = os.open(part, os.O_RDONLY"
                                        + " | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=directory_fd)\n"
                + "        os.close(directory_fd)\n"
                + "        directory_fd = child_fd\n"
                + "    os.mkdir(name, 0o755, dir_fd=directory_fd)\n"
                + "finally:\n"
                + "    os.close(directory_fd)\n");
    }

    /** 受控删除：只删授权根下的路径，目录递归 clear 后 rmdir，全程 O_NOFOLLOW。 */
    static String deleteCommand(String root, String[] parts) {
        return runBase64("import os\n"
                + "import stat\n\n"
                + "root = '" + root + "'\n"
                + "parts = " + partsTuple(parts) + "\n\n"
                + "def remove_entry(parent_fd, name):\n"
                + "    item_stat = os.stat(name, dir_fd=parent_fd, follow_symlinks=False)\n"
                + "    if not stat.S_ISDIR(item_stat.st_mode):\n"
                + "        os.unlink(name, dir_fd=parent_fd)\n"
                + "        return\n"
                + "    child_fd = os.open(name, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=parent_fd)\n"
                + "    try:\n"
                + "        for child_name in os.listdir(child_fd):\n"
                + "            remove_entry(child_fd, child_name)\n"
                + "    finally:\n"
                + "        os.close(child_fd)\n"
                + "    os.rmdir(name, dir_fd=parent_fd)\n\n"
                + "directory_fd = os.open(root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)\n"
                + "try:\n"
                + "    for part in parts[:-1]:\n"

                                + "        child_fd = os.open(part, os.O_RDONLY"
                                        + " | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=directory_fd)\n"
                + "        os.close(directory_fd)\n"
                + "        directory_fd = child_fd\n"
                + "    remove_entry(directory_fd, parts[-1])\n"
                + "finally:\n"
                + "    os.close(directory_fd)\n");
    }

    private static String firstLineWithPrefix(String output, String prefix) {
        if (output == null){ return null; }
        for (String line : output.split("\n")) {
            if (line.startsWith(prefix)){ return line.substring(prefix.length()); }
        }
        return null;
    }
}
