package com.wenqu.ai.service.market;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONWriter;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.skill.UserSkillStore;
import lombok.extern.slf4j.Slf4j;

/**
 * 市场物品包的落盘与读取（从 {@link MarketService} 抽出）。
 *
 * <p>物品包是「作者上传、他人下载」的不可信输入，因此这一族方法的共同底线是
 * <b>路径必须落在 payload 根目录内、大小必须限死、坏包一律 fail-loud</b>——
 * 散落在业务方法里时，任何一处忘了 normalize/startsWith 校验就是一次目录穿越。
 *
 * <p>拆出来的理由：这一族全是文件 IO + 序列化，与市场的上架/安装/统计逻辑无关。
 */
@Slf4j
@Component
public class MarketPayloadStore {

    private static final int MAX_SKILL_MD_BYTES = 512 * 1024;
    private static final int MAX_PAYLOAD_JSON_BYTES = 512 * 1024;
    private static final int MAX_SKILL_FILES = 50;

    private final AgentService agentService;
    private final UserSkillStore skillStore;
    /** 物品包根目录（与 user-data 同域，可配）。 */
    private final Path payloadRoot;

    public MarketPayloadStore(AgentService agentService, UserSkillStore skillStore,
                              @Value("${wenqu.market.payload-dir:user-data/market}") String payloadDir) {
        this.agentService = agentService;
        this.skillStore = skillStore;
        this.payloadRoot = Path.of(payloadDir == null || payloadDir.isBlank()
                ? "user-data/market" : payloadDir).toAbsolutePath().normalize();
    }

    /** 物品包路径：必须落在根目录内且文件存在（路径穿越与缺包都 fail-loud）。 */
    public Path payloadOf(MarketItem item) {
        Path root = payloadRoot;
        Path zip = root.resolve(item.getPayloadPath()).normalize();
        if (!zip.startsWith(root)){ throw new BizException("物品包路径不合法"); }
        if (!Files.isRegularFile(zip)) {
            throw new BizException("物品包缺失，请联系作者重新上架（已安装的副本不受影响）");
        }
        return zip;
    }

    /** 写入物品包字节：同样要求落在根目录内。 */
    public void writePayloadBytes(byte[] bytes, String rel) {
        Path root = payloadRoot;
        Path target = root.resolve(rel).normalize();
        if (!target.startsWith(root)){ throw new BizException("物品包路径不合法"); }
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
        } catch (IOException e) {
            throw new BizException("物品包写入失败：" + e.getMessage());
        }
    }

    /** 技能 → zip 字节（与技能页下载同一打包口径）。 */
    public byte[] skillZipBytes(String uid, String skillName) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            skillStore.writeZip(uid, skillName, out);
        } catch (IOException e) {
            throw new BizException("技能打包失败：" + e.getMessage());
        }
        return out.toByteArray();
    }

    /** 智能体 → 应用模板载荷：配置快照（VERSION_FIELDS 白名单，剔除 fork 后必断链的引用）。 */
    public String agentPayloadJson(Agent a) {
        JSONObject cfg = JSON.parseObject(agentService.configJson(a));
        // subAgentIds 引用别的智能体 id，装到谁名下都必断链——模板里带上只会制造幽灵引用
        cfg.remove("subAgentIds");
        JSONObject payload = new JSONObject();
        payload.put("agent", cfg);
        return payload.toJSONString(JSONWriter.Feature.WriteMapNullValue);
    }

    /** 工作流 → 载荷 JSON（与 /workflow/{id}/export 同一份格式）。 */
    public String workflowPayloadJson(String name, String description, String dsl) {
        JSONObject payload = new JSONObject();
        payload.put("name", name);
        payload.put("description", description == null ? "" : description);
        payload.put("dsl", dsl == null ? "" : dsl);
        return payload.toJSONString();
    }

    /** 读 JSON 载荷（agent/workflow）：文件缺失/超限/坏 JSON 都按「物品包损坏」fail-loud。 */
    public JSONObject payloadJson(MarketItem item) {
        Path file = payloadOf(item);
        try {
            long size = Files.size(file);
            if (size > MAX_PAYLOAD_JSON_BYTES){ throw new BizException("物品包过大（上限 512KB）"); }
            JSONObject o = JSON.parseObject(Files.readString(file, StandardCharsets.UTF_8));
            if (o == null){ throw new BizException("物品包内容为空"); }
            return o;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("物品包损坏，请联系作者重新上架");
        }
    }

    /** 详情页的载荷预览（pretty JSON，超限截断）。 */
    public String prettyPayload(MarketItem item) {
        try {
            String raw = Files.readString(payloadOf(item), StandardCharsets.UTF_8);
            if (raw.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_JSON_BYTES) {
                return raw.substring(0, MAX_PAYLOAD_JSON_BYTES / 2) + "\n…（内容过长已截断）";
            }
            return JSON.toJSONString(JSON.parseObject(raw), JSONWriter.Feature.PrettyFormat);
        } catch (Exception e) {
            return "（载荷读取失败：" + e.getMessage() + "）";
        }
    }

    /** 从快照 zip 里读 SKILL.md（详情页预览，让装的人在装前看到模型将读到的正文）。 */
    public String readSkillMd(MarketItem item) {
        if (!MarketItem.TYPE_SKILL.equals(item.getItemType())){ return ""; }
        try {
            Path zip = payloadOf(item);
            try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(zip), StandardCharsets.UTF_8)) {
                ZipEntry e;
                while ((e = zis.getNextEntry()) != null) {
                    if (e.isDirectory()){ continue; }
                    String n = e.getName();
                    if (!"SKILL.md".equals(n) && !n.endsWith("/SKILL.md")){ continue; }
                    return readCapped(zis);
                }
            }
            return "";
        } catch (IOException | RuntimeException e) {
            log.warn("[MARKET] 读取快照 SKILL.md 失败 item={}: {}", item.getId(), e.toString());
            return "";
        }
    }

    /** 读到上限就放弃（超限返回空串，宁可不预览也不把整包读进内存）。 */
    private static String readCapped(ZipInputStream zis) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int read = 0;
        int r;
        while ((r = zis.read(buf)) >= 0) {
            read += r;
            if (read > MAX_SKILL_MD_BYTES){ return ""; }
            out.write(buf, 0, r);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    /** 技能包内文件清单（详情页展示附件数量与名字；最多 50 条，不含目录）。 */
    public List<Map<String, Object>> skillFiles(MarketItem item) {
        if (!MarketItem.TYPE_SKILL.equals(item.getItemType())){ return List.of(); }
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            Path zip = payloadOf(item);
            try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(zip), StandardCharsets.UTF_8)) {
                ZipEntry e;
                while ((e = zis.getNextEntry()) != null && out.size() < MAX_SKILL_FILES) {
                    if (e.isDirectory()){ continue; }
                    String name = e.getName();
                    // SKILL.md 是正文本身，不算「附带文件」
                    if ("SKILL.md".equals(name) || name.endsWith("/SKILL.md")){ continue; }
                    Map<String, Object> f = new LinkedHashMap<>();
                    f.put("name", name);
                    f.put("size", e.getSize() < 0 ? 0 : e.getSize());
                    out.add(f);
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warn("[MARKET] 读取快照文件清单失败 item={}: {}", item.getId(), e.toString());
        }
        return out;
    }
}
