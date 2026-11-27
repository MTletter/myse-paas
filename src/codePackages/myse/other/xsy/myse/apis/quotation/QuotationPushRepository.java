package other.xsy.myse.apis.quotation;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.http.RkhdHttpClient;
import com.rkhd.platform.sdk.http.RkhdHttpData;

import java.util.*;

import other.xsy.myse.apis.*;

/** 查询和关联预取；保持原接口处理顺序与异常规则。 */
final class QuotationPushRepository extends QuotationPushSupport {
    private final QuotationPushService context;

    QuotationPushRepository(QuotationPushService context) {
        this.context = context;
    }

    Map<Long, Map<String, ExistingDetail>> queryExistingDetailsByQuoteIds(Set<Long> quoteIds) {
        Map<Long, Map<String, ExistingDetail>> map = new HashMap<>();
        if (quoteIds.isEmpty()) {
            return map;
        }
        StringBuilder inClause = new StringBuilder();
        for (Long id : quoteIds) {
            if (inClause.length() > 0) {
                inClause.append(",");
            }
            inClause.append(id);
        }
        String xoql = "SELECT id, quoteId__c, posicion__c, requestedDeliveryDate__c FROM quoteDetail__c"
                + " WHERE quoteId__c IN (" + inClause + ")";
        logger.debug(TAG + " 内部XOQL: " + xoql);
        try {
            RkhdHttpData httpData = RkhdHttpData.newBuilder()
                    .callString("/rest/data/v2.0/query/xoql")
                    .callType("POST")
                    .formData("xoql", xoql)
                    .build();
            String respStr = RkhdHttpClient.instance().performRequest(httpData);
            if (respStr != null && !respStr.trim().isEmpty()) {
                JSONArray records = extractRecords(JSON.parseObject(respStr));
                if (records != null) {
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
                        Map<String, ExistingDetail> byPos = map.get(quoteId);
                        if (byPos == null) {
                            byPos = new HashMap<>();
                            map.put(quoteId, byPos);
                        }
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
                }
            }
            logger.info(TAG + " 已有明细预查询: quoteId数=" + quoteIds.size() + " 命中报价单数=" + map.size());
        } catch (Exception e) {
            logger.warn(TAG + " 内部XOQL查询已有明细失败", e);
        }
        return map;
    }
}
