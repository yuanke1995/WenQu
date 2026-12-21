package com.wenqu.ai.service.tenant;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.vo.tenant.TenantMaterialVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import com.wenqu.ai.service.retrieval.ImageUrlSigner;

/**
 * 租户开通申请的材料信息归一化与出参签名。
 *
 * <p>从 {@link TenantRequestService} 拆出，负责入库前校验与出参时按当前鉴权开关重新签名。</p>
 */
@Component
@RequiredArgsConstructor
public class TenantRequestMaterials {

    private final ImageUrlSigner imageUrlSigner;

    /** 材料只接受本站上传通道产生的对象：name + path（/ai/images/tenant-materials/…）+ size，最多 5 份 */
    String normalize(String materials) {
        if (materials == null || materials.isBlank()){ return null; }
        try {
            JSONArray arr = JSON.parseArray(materials);
            if (arr == null || arr.isEmpty()){ return null; }
            if (arr.size() > 5){ throw new BizException("最多上传 5 份材料"); }
            JSONArray out = new JSONArray();
            for (Object o : arr) {
                if (!(o instanceof JSONObject src)){ continue; }
                String path = src.getString("path");
                if (path == null || !path.startsWith("/ai/images/tenant-materials/")){ continue; }
                JSONObject one = new JSONObject();
                one.put("name", trimName(src.getString("name"), 120));
                one.put("path", path);
                one.put("size", src.getLongValue("size"));
                out.add(one);
            }
            return out.isEmpty() ? null : out.toJSONString();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("材料信息格式不对，请重新上传");
        }
    }

    /** 出参时按当前鉴权开关重新签名（入库的是纯路径，签名会过期） */
    List<TenantMaterialVo> signed(String json) {
        List<TenantMaterialVo> out = new ArrayList<>();
        if (json == null || json.isBlank()){ return out; }
        try {
            JSONArray arr = JSON.parseArray(json);
            for (Object o : arr) {
                if (o instanceof JSONObject m) {
                    String path = m.getString("path");
                    String url = path != null && !path.isBlank() ? imageUrlSigner.signUrl(path) : null;
                    Long size = m.containsKey("size") ? m.getLong("size") : null;
                    out.add(new TenantMaterialVo(m.getString("name"), path, size, url));
                }
            }
            return out;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private static String trimName(String v, int max) {
        if (v == null){ return null; }
        String s = v.trim();
        if (s.isEmpty()){ return null; }
        if (s.length() > max){ throw new BizException("内容过长（上限 " + max + " 字）"); }
        return s;
    }
}
