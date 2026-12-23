package com.wenqu.ai.service.provider;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import com.wenqu.ai.service.model.ModelReferenceScanner;
import com.wenqu.ai.vo.provider.ProviderReplaceItemVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 供应商引用批量替换的域级事务执行器与剩余引用统计。
 * <p>每个引用域一个事务：域内多行写失败整体回滚并记一条域失败项，其余域继续。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProviderRefTxRunner {

    private final TransactionTemplate transactionTemplate;
    private final ModelReferenceScanner scanner;

    /** 单个引用域的替换动作（入参是该域待填的成功/失败结果列表）。 */
    @FunctionalInterface
    public interface DomainAction {
        void apply(List<ProviderReplaceItemVo> replaced, List<ProviderReplaceItemVo> failed);
    }

    public void run(String domain, List<ProviderReplaceItemVo> replaced,
                    List<ProviderReplaceItemVo> failed, DomainAction action) {
        List<ProviderReplaceItemVo> r = new ArrayList<>();
        List<ProviderReplaceItemVo> f = new ArrayList<>();
        try {
            transactionTemplate.executeWithoutResult(status -> action.apply(r, f));
            replaced.addAll(r);
            failed.addAll(f);
        } catch (Exception e) {
            log.error("[RefReplace] {} 域替换失败，已回滚: {}", domain, e.getMessage(), e);
            failed.add(new ProviderReplaceItemVo(domain, "整域回滚", null,
                    "替换失败，本域已回滚：" + e.getMessage()));
        }
    }

    public int remainingOf(String providerId, String uid) {
        return scanner.countOf(providerId, uid);
    }
}
