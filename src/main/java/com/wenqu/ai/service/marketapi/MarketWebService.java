package com.wenqu.ai.service.marketapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.MarketQuery;
import com.wenqu.ai.dto.MarketInstallRequest;
import com.wenqu.ai.dto.MarketMetaRequest;
import com.wenqu.ai.dto.MarketPublishRequest;
import com.wenqu.ai.dto.MarketStatusRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.service.market.MarketService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.market.MarketDeleteVo;
import com.wenqu.ai.vo.market.MarketDetailVo;
import com.wenqu.ai.vo.market.MarketInstallVo;
import com.wenqu.ai.vo.market.MarketInstalledPageVo;
import com.wenqu.ai.vo.market.MarketItemVo;
import com.wenqu.ai.vo.market.MarketPageVo;
import com.wenqu.ai.vo.market.MarketStatsVo;
import com.wenqu.ai.vo.market.MarketUpdatesVo;
import com.wenqu.ai.vo.market.MarketVersionsVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;

/** 市场接口编排：登录身份守卫、列表/已装聚合、发布分派与下载元信息准备。 */
@Service
@RequiredArgsConstructor
public class MarketWebService {

    private final MarketService market;

    public ResultJson<MarketPageVo> list(MarketQuery query) {
        String uid = uid();
        return ResultJson.ok(new MarketPageVo(
                market.list(new MarketService.ListReq(uid, query.getType(), query.getKeyword(),
                        query.getTag(), query.isMine(), query.getSort(), query.getPage(),
                        query.getPageSize())),
                market.total(uid, query.getType(), query.getKeyword(), query.getTag(), query.isMine()),
                Math.max(1, query.getPage()),
                query.getPageSize() <= 0 ? 24 : Math.min(query.getPageSize(), 100),
                market.counts(uid, query.getKeyword(), query.getTag())));
    }

    public ResultJson<MarketDetailVo> detail(String id) {
        return ResultJson.ok(market.detail(uid(), id));
    }

    public ResultJson<MarketInstalledPageVo> installed(String type, String keyword, int page, int pageSize) {
        String uid = uid();
        MarketInstalledPageVo pageVo = market.installed(uid, type, keyword, page, pageSize);
        return ResultJson.ok(new MarketInstalledPageVo(pageVo.items(), pageVo.total(), pageVo.page(),
                pageVo.pageSize(), market.counts(uid, null, null)));
    }

    public ResultJson<MarketUpdatesVo> updates() {
        return ResultJson.ok(market.updates(uid()));
    }

    public ResultJson<MarketVersionsVo> versions(String id) {
        return ResultJson.ok(market.versions(uid(), id));
    }

    public ResultJson<MarketItemVo> updateMeta(String id, MarketMetaRequest body) {
        return ResultJson.ok(market.updateMeta(uid(), id,
                text(body == null ? null : body.getSummary()),
                text(body == null ? null : body.getDescription()),
                text(body == null ? null : body.getTags())), "已保存");
    }

    public ResultJson<MarketStatsVo> myStats(int days) {
        return ResultJson.ok(market.myStats(uid(), days));
    }

    public MarketDownload download(String id) {
        MarketItem row = market.requireItem(id);
        boolean isSkill = MarketItem.TYPE_SKILL.equals(row.getItemType());
        Path file = market.payloadZip(uid(), id);
        String filename = URLEncoder.encode(row.getName() + (isSkill ? ".zip" : ".json"),
                StandardCharsets.UTF_8).replace("+", "%20");
        return new MarketDownload(file, isSkill ? "application/zip" : "application/json", filename);
    }

    public ResultJson<MarketItemVo> publish(MarketPublishRequest body) {
        Map<String, Object> values = body == null ? Map.of() : body.toMap();
        Object typeValue = values.get("type");
        String type = typeValue == null ? null : String.valueOf(typeValue);
        if ("mcp".equalsIgnoreCase(type == null ? "" : type.trim())) {
            return ResultJson.ok(market.publishMcp(uid(), values), "已上架");
        }
        MarketItemVo item = market.publish(new MarketService.PublishReq(uid(),
                type, text(values.get("ref")),
                text(values.get("summary")), text(values.get("description")),
                text(values.get("tags")), text(values.get("version")), text(values.get("releaseNote"))));
        return ResultJson.ok(item, "已上架");
    }

    public ResultJson<MarketInstallVo> install(String id, MarketInstallRequest body) {
        boolean overwrite = body != null && flag(body.getOverwrite());
        return ResultJson.ok(market.install(uid(), id, overwrite), "已安装");
    }

    public ResultJson<MarketItemVo> status(String id, MarketStatusRequest body) {
        boolean online = flag(body == null ? null : body.getOnline());
        return ResultJson.ok(market.setStatus(uid(), id, online), online ? "已上架" : "已下架");
    }

    public ResultJson<MarketDeleteVo> delete(String id) {
        market.delete(uid(), id);
        return ResultJson.ok(new MarketDeleteVo(id), "已删除");
    }

    private static String uid() {
        String uid = RequestUser.uid();
        if (uid == null || uid.isBlank() || RequestUser.SYSTEM.equals(uid)) {
            throw new BizException(401, "请先登录后再使用市场");
        }
        return uid;
    }

    private static String text(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static boolean flag(Object o) {
        if (o instanceof Boolean b){ return b; }
        return o != null && "true".equalsIgnoreCase(String.valueOf(o).trim());
    }

    public record MarketDownload(Path file, String contentType, String filename) {
    }
}
