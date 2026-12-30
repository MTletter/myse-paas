package other.xsy.myse.apis.order;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.exception.ScriptBusinessException;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.service.XoqlService;
import other.xsy.myse.apis.push.PushQueries;
import other.xsy.myse.utils.InternalXoql;
import other.xsy.myse.utils.JsonValues;
import other.xsy.myse.utils.QueryUtil;
import other.xsy.myse.utils.SapReferenceQuery;
import other.xsy.myse.utils.XoqlRecords;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static other.xsy.myse.apis.push.PushQueries.QUERY_BATCH_SIZE;
import static other.xsy.myse.apis.push.SapDocumentValues.extractTs;
import static other.xsy.myse.apis.push.SapDocumentValues.formatDate;
import static other.xsy.myse.apis.push.SapDocumentValues.itemCustomerCode;
import static other.xsy.myse.apis.push.SapDocumentValues.normalizeKunnr;
import static other.xsy.myse.apis.push.SapDocumentValues.text;
import static other.xsy.myse.apis.push.SapDocumentValues.trimToNull;
import static other.xsy.myse.utils.SapReferenceQuery.escapeLiteral;

final class OrderPushRepository extends OrderPushSupport {
    private static final int QUERY_PAGE_SIZE = 300;
    private static final int MAX_QUOTE_DETAIL_ROWS = 50000;
    private static final int MAX_SUBSCRIPTION_ROWS = 50000;

    private final PushQueries queries = new PushQueries(TAG);

    References prefetch(List<Doc> docs) throws ScriptBusinessException {
        Set<String> orderNumbers = new HashSet<>();
        Set<String> kunnrs = new HashSet<>();
        Set<String> bukrsSet = new HashSet<>();
        Set<String> vgbels = new HashSet<>();
        Set<String> matNos = new HashSet<>();
        // 发货地址唯一键：送达方客户号 CUSTOMERID（头 + 行，行级缺失时回退头）
        Set<String> shipToCodes = new HashSet<>();
        for (Doc doc : docs) {
            orderNumbers.add(doc.orderNumber);
            if (doc.bukrs != null) {
                bukrsSet.add(doc.bukrs);
            }
            String vgbel = text(doc.header, "VGBEL");
            if (vgbel != null) {
                vgbels.add(vgbel);
            }
            String purchaser = text(doc.header, "PURCHASERID");
            if (purchaser != null) {
                kunnrs.add(normalizeKunnr(purchaser));
            }
            String hdrCustomer = normalizeKunnr(text(doc.header, "CUSTOMERID"));
            if (hdrCustomer != null) {
                shipToCodes.add(hdrCustomer);
                // 送达方客户号也入 kunnrs，反查 account（供 shipToCode__c 送达方账户赋值）
                kunnrs.add(hdrCustomer);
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
                String itemCustomer = itemCustomerCode(item);
                if (itemCustomer != null) {
                    shipToCodes.add(normalizeKunnr(itemCustomer));
                }
            }
        }

        References refs = new References();
        refs.orders = queries.orders(orderNumbers);
        refs.quotes = queries.quotes(vgbels);
        refs.accounts = queries.ids("account", "kunnr__c", kunnrs);
        refs.salesOrgs = queries.ids("saleorg__c", "companyCode__c", bukrsSet);
        refs.products = queries.ids("product", "productCode__c", matNos);
        refs.pricesByOrg = queries.priceRestrictions(refs.products.values(), refs.salesOrgs.values());
        refs.shipTo = queryShipToPartyIds(refs.accounts, shipToCodes);
        refs.orderStatus = QueryUtil.picklists("order__c").values("orderStatus__c");
        QueryUtil.Picklists lines = QueryUtil.picklists("orderDetail__c");
        refs.lineStatus = lines.values("lineItemStatus__c");
        refs.lineLabels = lines.labels("lineItemStatus__c");
        return refs;
    }

    /** 主单写入后才能取得本批新单 ID。 */
    void prefetchDetails(List<Doc> docs, References refs) {
        Set<Long> ids = new HashSet<>();
        for (Doc doc : docs) {
            if (doc.orderId != null) {
                ids.add(doc.orderId);
            }
        }
        refs.details = queryExistingDetailsByOrderIds(ids);
        refs.shippingPoints = queryShippingPointDescMap(docs);
    }

    private Map<String, String> queryShippingPointDescMap(List<Doc> docs) {
        Map<String, String> map = new HashMap<>();
        try {
            // 本批用到的 VSTEL（仅用于日志与提示，不参与过滤：发运地点是主数据，直接全量取）
            Set<String> vstelUsed = new HashSet<>();
            for (Doc doc : docs) {
                if (doc == null || doc.details == null) {
                    continue;
                }
                for (int i = 0; i < doc.details.size(); i++) {
                    JSONObject item = doc.details.getJSONObject(i);
                    if (item != null) {
                        String v = text(item, "VSTEL");
                        if (v != null) {
                            vstelUsed.add(v.toUpperCase());
                        }
                    }
                }
            }
            if (vstelUsed.isEmpty()) {
                return map;
            }

            String sql = "SELECT id, name, shipToDesc__c FROM shippingPoint__c LIMIT 0, "
                    + SHIPPING_POINT_LIMIT;
            QueryResult<JSONObject> rt = XoqlService.instance().query(sql);
            if (rt == null || rt.getRecords() == null) {
                logger.warn(TAG + " 查 shippingPoint__c 失败，发运地点将保留 SAP 原值");
                return map;
            }
            int blankDesc = 0;
            for (JSONObject o : rt.getRecords()) {
                String name = trimToNull(o.getString("name"));
                if (name == null) {
                    continue;
                }
                String desc = trimToNull(o.getString("shipToDesc__c"));
                if (desc == null) {
                    blankDesc++;
                }
                // shipToDesc__c 为空的记录不入映射（调用方会保留 SAP 原值并 warn）
                if (desc != null) {
                    map.put(name.toUpperCase(), desc);
                }
            }
            logger.info(TAG + " 发运地点主数据: shippingPoint__c " + rt.getRecords().size() + " 条"
                    + "（其中 " + blankDesc + " 条 shipToDesc__c 为空不参与匹配）, 本批用到 VSTEL "
                    + vstelUsed.size() + " 个, 命中描述 " + map.size() + " 个");
        } catch (Exception e) {
            logger.error(TAG + " 预取发运地点描述失败，发运地点将保留 SAP 原值", e);
        }
        return map;
    }

    private Map<String, Long> queryShipToPartyIds(Map<String, Long> accountMap, Set<String> shipToCodes) {
        Map<String, Long> map = new HashMap<>();
        if (accountMap == null || accountMap.isEmpty() || shipToCodes == null || shipToCodes.isEmpty()) {
            return map;
        }
        // 账户 id 去重（同一批订单通常只有少量账户）
        StringBuilder accIn = new StringBuilder();
        for (Long id : new LinkedHashSet<>(accountMap.values())) {
            if (id == null) {
                continue;
            }
            if (accIn.length() > 0) {
                accIn.append(",");
            }
            accIn.append(id);
        }
        if (accIn.length() == 0) {
            return map;
        }
        List<String> codes = new ArrayList<>(shipToCodes);
        for (int from = 0; from < codes.size(); from += QUERY_BATCH_SIZE) {
            List<String> part = codes.subList(from, Math.min(from + QUERY_BATCH_SIZE, codes.size()));
            String xoql = "SELECT id, purchaseId__c, kunnr__c FROM shipToParty__c"
                    + " WHERE purchaseId__c IN (" + accIn + ")"
                    + " AND kunnr__c IN (" + SapReferenceQuery.quotedLiterals(part) + ") LIMIT 0, 2000";
            logger.debug(TAG + " SQL: " + xoql);
            try {
                QueryResult<JSONObject> qr = XoqlService.instance().query(xoql);
                if (qr != null && qr.getRecords() != null) {
                    for (JSONObject rec : qr.getRecords()) {
                        if (rec == null) {
                            continue;
                        }
                        Long id = rec.getLong("id");
                        Long accId = rec.getLong("purchaseId__c");
                        String kunnr = normalizeKunnr(rec.getString("kunnr__c"));
                        if (id == null || accId == null || kunnr == null) {
                            continue;
                        }
                        String key = accId + "#" + kunnr;
                        Long prev = map.get(key);
                        if (prev == null || id < prev) {
                            map.put(key, id);
                        }
                    }
                }
                logger.info(TAG + " 发货地址预查询: 账户=" + accIn + " 编码入参=" + part.size() + " 命中=" + map.size());
            } catch (Exception e) {
                logger.error(TAG + " 预查询发货地址失败: " + e.getMessage(), e);
            }
        }
        return map;
    }

    /** 按源报价单和归一化行号预取日期，沿用已有的报价明细内部 XOQL 查询口径。 */
    Map<Long, Map<Integer, Long>> querySourceQuoteDates(Set<Long> quoteIds) {
        Map<Long, Map<Integer, Long>> dates = new HashMap<>();
        List<Long> ids = new ArrayList<>(quoteIds);
        for (int from = 0; from < ids.size(); from += QUERY_BATCH_SIZE) {
            List<Long> part = ids.subList(from, Math.min(from + QUERY_BATCH_SIZE, ids.size()));
            String baseSql = "SELECT id, quoteId__c, posicion__c, requestedDeliveryDate__c FROM quoteDetail__c"
                    + " WHERE quoteId__c IN (" + SapReferenceQuery.joinIds(part) + ")";
            try {
                Map<Long, Map<Integer, Long>> batchDates = loadQuoteDateBatch(baseSql);
                dates.putAll(batchDates);
            } catch (Exception e) {
                logger.warn(TAG + " 转单通知预查报价明细失败 quoteIds=" + part, e);
            }
        }
        return dates;
    }

    private Map<Long, Map<Integer, Long>> loadQuoteDateBatch(String baseSql) throws Exception {
        Map<Long, Map<Integer, Long>> dates = new HashMap<>();
        for (int offset = 0; offset < MAX_QUOTE_DETAIL_ROWS; offset += QUERY_PAGE_SIZE) {
            String sql = baseSql + " ORDER BY id LIMIT " + offset + ", " + QUERY_PAGE_SIZE;
            JSONArray records = XoqlRecords.documents(JSON.parseObject(InternalXoql.request(sql)));
            if (records == null) {
                throw new IllegalStateException("报价明细查询响应缺少 records");
            }
            for (int i = 0; i < records.size(); i++) {
                JSONObject row = records.getJSONObject(i);
                if (row == null) {
                    continue;
                }
                Long quoteId = JsonValues.readLookupId(row, "quoteId__c");
                Integer position = parsePosKey(row.getString("posicion__c"));
                Long date = extractTs(row.get("requestedDeliveryDate__c"));
                if (quoteId == null || position == null || date == null) {
                    continue;
                }
                Map<Integer, Long> byPosition = dates.computeIfAbsent(quoteId, ignored -> new HashMap<>());
                if (!byPosition.containsKey(position)) {
                    byPosition.put(position, date);
                } else if (byPosition.get(position) != null
                        && !formatDate(byPosition.get(position)).equals(formatDate(date))) {
                    logger.warn(TAG + " 转单通知跳过日期冲突的报价明细 quoteId=" + quoteId + ", 行号=" + position);
                    byPosition.put(position, null);
                }
            }
            if (records.size() < QUERY_PAGE_SIZE) {
                return dates;
            }
        }
        throw new IllegalStateException("报价明细查询达到上限，数据不完整");
    }

    Map<Long, List<JSONObject>> queryActiveSubscriptions(Set<Long> detailIds) {
        Map<Long, List<JSONObject>> subscriptions = new HashMap<>();
        List<Long> ids = new ArrayList<>(detailIds);
        for (int from = 0; from < ids.size(); from += QUERY_BATCH_SIZE) {
            List<Long> part = ids.subList(from, Math.min(from + QUERY_BATCH_SIZE, ids.size()));
            String baseSql = "SELECT id, orderDetail__c, subscriber__c, order__c, account__c FROM subscribe__c"
                    + " WHERE isSubscribed__c = 1 AND orderDetail__c IN (" + SapReferenceQuery.joinIds(part) + ")";
            try {
                subscriptions.putAll(loadSubscriptionBatch(baseSql));
            } catch (Exception e) {
                logger.warn(TAG + " 有效订阅查询失败 detailIds=" + part, e);
            }
        }
        return subscriptions;
    }

    private Map<Long, List<JSONObject>> loadSubscriptionBatch(String baseSql) throws Exception {
        Map<Long, List<JSONObject>> subscriptions = new HashMap<>();
        for (int offset = 0; offset < MAX_SUBSCRIPTION_ROWS; offset += QUERY_PAGE_SIZE) {
            String sql = baseSql + " ORDER BY id LIMIT " + offset + ", " + QUERY_PAGE_SIZE;
            JSONArray records = XoqlRecords.documents(JSON.parseObject(InternalXoql.request(sql)));
            if (records == null) {
                throw new IllegalStateException("有效订阅查询响应缺少 records");
            }
            for (int i = 0; i < records.size(); i++) {
                JSONObject row = records.getJSONObject(i);
                Long detailId = row == null ? null : JsonValues.asLong(row.get("orderDetail__c"));
                if (detailId != null) {
                    subscriptions.computeIfAbsent(detailId, ignored -> new ArrayList<>()).add(row);
                }
            }
            if (records.size() < QUERY_PAGE_SIZE) {
                return subscriptions;
            }
        }
        throw new IllegalStateException("有效订阅查询达到上限，数据不完整");
    }

    private Map<Long, Map<Integer, ExistingDetail>> queryExistingDetailsByOrderIds(Set<Long> orderIds) {
        Map<Long, Map<Integer, ExistingDetail>> map = new HashMap<>();
        if (orderIds.isEmpty()) {
            return map;
        }
        String inClause = SapReferenceQuery.joinIds(orderIds);
        String xoql = "SELECT id, order__c, posicion__c, requestedDeliveryDate__c, promiseDate__c,"
                + " lineItemStatus__c FROM orderDetail__c WHERE order__c IN (" + inClause + ")";
        logger.debug(TAG + " 内部XOQL: " + xoql);
        try {
            JSONArray records = InternalXoql.documentRows(xoql, true);
            for (int i = 0; i < records.size(); i++) {
                JSONObject rec = records.getJSONObject(i);
                if (rec == null) {
                    continue;
                }
                Object id = rec.get("id");
                Long orderId = rec.getLong("order__c");
                Integer posKey = parsePosKey(trimToNull(rec.getString("posicion__c")));
                if (id == null || orderId == null || posKey == null) {
                    continue;
                }
                Map<Integer, ExistingDetail> byPos = map.computeIfAbsent(orderId, key -> new HashMap<>());
                ExistingDetail ref = new ExistingDetail();
                ref.id = Long.parseLong(id.toString());
                ref.requestedDeliveryDate = rec.getLong("requestedDeliveryDate__c");
                ref.promiseDate = rec.getLong("promiseDate__c");
                ref.lineStatus = rec.getInteger("lineItemStatus__c");
                ExistingDetail prevRef = byPos.put(posKey, ref);
                if (prevRef != null && !prevRef.id.equals(ref.id)) {
                    logger.warn(TAG + " 订单明细行号重复(数字化后相同): orderId=" + orderId
                            + ", posKey=" + posKey + ", 已有id=" + prevRef.id + ", 本次id=" + ref.id
                            + "（保留先查到的 " + prevRef.id + "）");
                    byPos.put(posKey, prevRef);
                }
            }
            logger.info(TAG + " 已有明细预查询: orderId数=" + orderIds.size() + " 命中订单数=" + map.size());
        } catch (Exception e) {
            logger.warn(TAG + " 内部XOQL查询已有明细失败", e);
        }
        return map;
    }

    Long findOrderIdByNumber(String orderNumber) {
        String xoql = "SELECT id FROM order__c WHERE orderNumberAutoGenerate__c = '"
                + escapeLiteral(orderNumber) + "' LIMIT 1";
        logger.debug(TAG + " 内部XOQL: " + xoql);
        try {
            JSONArray records = XoqlRecords.documents(JSON.parseObject(InternalXoql.request(xoql)));
            if (records != null) {
                for (int i = 0; i < records.size(); i++) {
                    Object id = records.getJSONObject(i).get("id");
                    if (id != null) {
                        return Long.parseLong(id.toString());
                    }
                }
            }
        } catch (Exception e) {
            logger.warn(TAG + " 内部XOQL查询失败: " + xoql, e);
        }
        return null;
    }
}
