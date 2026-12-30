package other.xsy.myse.apis.quotation;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.exception.ScriptBusinessException;
import other.xsy.myse.apis.push.PushQueries;
import other.xsy.myse.utils.InternalXoql;
import other.xsy.myse.utils.QueryUtil;
import other.xsy.myse.utils.SapReferenceQuery;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static other.xsy.myse.apis.push.SapDocumentValues.extractTs;
import static other.xsy.myse.apis.push.SapDocumentValues.text;
import static other.xsy.myse.apis.push.SapDocumentValues.trimToNull;

final class QuotationPushRepository extends QuotationPushSupport {
    private final PushQueries queries = new PushQueries(TAG);

    References prefetch(List<Doc> docs) throws ScriptBusinessException {
        Set<String> quoteNumbers = new HashSet<>();
        Set<String> kunnrs = new HashSet<>();
        Set<String> bukrsSet = new HashSet<>();
        Set<String> matNos = new HashSet<>();
        for (Doc doc : docs) {
            quoteNumbers.add(doc.orderNumber);
            if (doc.bukrs != null) {
                bukrsSet.add(doc.bukrs);
            }
            String purchaser = text(doc.header, "PURCHASERID");
            if (purchaser == null) {
                purchaser = text(doc.header, "CUSTOMERID");
            }
            if (purchaser != null) {
                kunnrs.add(String.valueOf(Long.parseLong(purchaser)));
            }
            if (doc.details == null) {
                continue;
            }
            for (int i = 0; i < doc.details.size(); i++) {
                JSONObject item = doc.details.getJSONObject(i);
                if (item == null) {
                    continue;
                }
                String matNo = text(item, "CATALOGNUMBER");
                if (matNo != null) {
                    matNos.add(matNo);
                }
            }
        }

        References refs = new References();
        refs.quotes = queries.quotes(quoteNumbers);
        refs.accounts = queries.ids("account", "kunnr__c", kunnrs);
        refs.salesOrgs = queries.ids("saleorg__c", "companyCode__c", bukrsSet);
        refs.products = queries.ids("product", "productCode__c", matNos);
        refs.pricesByOrg = queries.priceRestrictions(refs.products.values(), refs.salesOrgs.values());
        QueryUtil.Picklists options = QueryUtil.picklists("quote__c");
        refs.statusValues = options.values("quoteStatus__c");
        refs.statusLabels = options.labels("quoteStatus__c");
        return refs;
    }

    /** 主单写入后才能取得本批新单 ID。 */
    void prefetchDetails(List<Doc> docs, References refs) {
        Set<Long> ids = new HashSet<>();
        for (Doc doc : docs) {
            if (doc.quoteId != null) {
                ids.add(doc.quoteId);
            }
        }
        refs.details = queryExistingDetailsByQuoteIds(ids);
    }

    private Map<Long, Map<String, ExistingDetail>> queryExistingDetailsByQuoteIds(Set<Long> quoteIds) {
        Map<Long, Map<String, ExistingDetail>> map = new HashMap<>();
        if (quoteIds.isEmpty()) {
            return map;
        }
        String xoql = "SELECT id, quoteId__c, posicion__c, requestedDeliveryDate__c FROM quoteDetail__c"
                + " WHERE quoteId__c IN (" + SapReferenceQuery.joinIds(quoteIds) + ")";
        logger.debug(TAG + " 内部XOQL: " + xoql);
        try {
            JSONArray records = InternalXoql.documentRows(xoql, false);
            for (int i = 0; i < records.size(); i++) {
                JSONObject rec = records.getJSONObject(i);
                if (rec == null) {
                    continue;
                }
                Object id = rec.get("id");
                Long quoteId = rec.getLong("quoteId__c");
                String pos = normalizePos(trimToNull(rec.getString("posicion__c")));
                if (id == null || quoteId == null || pos == null) {
                    continue;
                }
                Map<String, ExistingDetail> byPos = map.computeIfAbsent(quoteId, key -> new HashMap<>());
                ExistingDetail ref = new ExistingDetail();
                ref.id = Long.parseLong(id.toString());
                ref.requestedDeliveryDate = extractTs(rec.get("requestedDeliveryDate__c"));
                ExistingDetail prevRef = byPos.put(pos, ref);
                if (prevRef != null && !prevRef.id.equals(ref.id)) {
                    logger.warn(TAG + " 报价单明细行号重复(归一化后相同): quoteId=" + quoteId
                            + ", posKey=" + pos + ", 已有id=" + prevRef.id + ", 本次id=" + ref.id
                            + "（保留先查到的 " + prevRef.id + "）");
                    byPos.put(pos, prevRef);
                }
            }
            logger.info(TAG + " 已有明细预查询: quoteId数=" + quoteIds.size() + " 命中报价单数=" + map.size());
        } catch (Exception e) {
            logger.warn(TAG + " 内部XOQL查询已有明细失败", e);
        }
        return map;
    }
}
