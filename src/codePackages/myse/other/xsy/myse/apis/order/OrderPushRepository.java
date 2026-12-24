package other.xsy.myse.apis.order;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.http.RkhdHttpClient;
import com.rkhd.platform.sdk.http.RkhdHttpData;
import com.rkhd.platform.sdk.service.XoqlService;
import other.xsy.myse.utils.InternalXoql;
import other.xsy.myse.utils.JsonValues;
import other.xsy.myse.utils.SapReferenceQuery;
import java.util.*;

import other.xsy.myse.apis.*;

/** 查询和关联预取；保持原接口处理顺序与异常规则。 */
final class OrderPushRepository extends OrderPushSupport {
    private static final int QUERY_PAGE_SIZE = 300;
    private static final int MAX_QUOTE_DETAIL_ROWS = 50000;
    private static final int MAX_SUBSCRIPTION_ROWS = 50000;

    private final OrderPushService context;

    OrderPushRepository(OrderPushService context) {
        this.context = context;
    }

    Map<String, String> queryShippingPointDescMap(List<Doc> docs) {
        Map<String, String> map = new HashMap<>();
        try {
            // 本批用到的 VSTEL（仅用于日志与提示，不参与过滤：发运地点是主数据，直接全量取）
            Set<String> vstelUsed = new HashSet<>();
            for (Doc doc : docs) {
                if (doc == null || doc.dtl == null) {
                    continue;
                }
                for (int i = 0; i < doc.dtl.size(); i++) {
                    JSONObject item = doc.dtl.getJSONObject(i);
                    if (item != null) {
                        String v = trimToNull(asString(item, "VSTEL"));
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

    Map<String, JSONObject> queryOrdersByNumbers(Set<String> orderNumbers) {
        Map<String, JSONObject> map = new HashMap<>();
        if (orderNumbers.isEmpty()) {
            return map;
        }
        List<String> list = new ArrayList<>(orderNumbers);
        for (int from = 0; from < list.size(); from += QUERY_BATCH_SIZE) {
            List<String> part = list.subList(from, Math.min(from + QUERY_BATCH_SIZE, list.size()));
            String xoql = "SELECT id, orderNumberAutoGenerate__c, ownerId, purchaseId__c,creator__c FROM order__c"
                    + " WHERE orderNumberAutoGenerate__c IN (" + buildInClause(part) + ")";
            logger.debug(TAG + " SQL: " + xoql);
            try {
                QueryResult<JSONObject> qr = XoqlService.instance().query(xoql);
                if (qr != null && qr.getRecords() != null) {
                    for (JSONObject rec : qr.getRecords()) {
                        if (rec == null) {
                            continue;
                        }
                        String num = rec.getString("orderNumberAutoGenerate__c");
                        if (num != null) {
                            map.put(num, rec);
                        }
                    }
                }
                logger.info(TAG + " 订单预查询: 入参=" + part.size() + " 命中=" + map.size());
            } catch (Exception e) {
                logger.error(TAG + " 预查询订单失败: " + e.getMessage(), e);
            }
        }
        return map;
    }

    Map<String, Long> queryShipToPartyIds(Map<String, Long> accountMap, Set<String> shipToCodes) {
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
                    + " AND kunnr__c IN (" + buildInClause(part) + ") LIMIT 0, 2000";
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
            JSONArray records = extractRecords(JSON.parseObject(InternalXoql.request(sql)));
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
            JSONArray records = extractRecords(JSON.parseObject(InternalXoql.request(sql)));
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

    Map<Long, Map<Integer, ExistingDetail>> queryExistingDetailsByOrderIds(Set<Long> orderIds) {
        Map<Long, Map<Integer, ExistingDetail>> map = new HashMap<>();
        if (orderIds.isEmpty()) {
            return map;
        }
        StringBuilder inClause = new StringBuilder();
        for (Long id : orderIds) {
            if (inClause.length() > 0) {
                inClause.append(",");
            }
            inClause.append(id);
        }
        String xoql = "SELECT id, order__c, posicion__c, requestedDeliveryDate__c, promiseDate__c,"
                + " lineItemStatus__c FROM orderDetail__c WHERE order__c IN (" + inClause + ")";
        logger.debug(TAG + " 内部XOQL: " + xoql);
        try {
            RkhdHttpData httpData = RkhdHttpData.newBuilder()
                    .callString("/rest/data/v2.0/query/xoql")
                    .callType("POST")
                    .formData("useSimpleCode", "true")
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
                        Long orderId = rec.getLong("order__c");
                        Integer posKey = parsePosKey(trimToNull(rec.getString("posicion__c")));
                        if (id == null || orderId == null || posKey == null) {
                            continue;
                        }
                        Map<Integer, ExistingDetail> byPos = map.get(orderId);
                        if (byPos == null) {
                            byPos = new HashMap<>();
                            map.put(orderId, byPos);
                        }
                        ExistingDetail ref = new ExistingDetail();
                        ref.id = Long.parseLong(id.toString());
                        ref.requestedDeliveryDate = rec.getLong("requestedDeliveryDate__c");
                        ref.promiseDate = rec.getLong("promiseDate__c");
                        ref.lineItemStatus__c = rec.getInteger("lineItemStatus__c");
                        ExistingDetail prevRef = byPos.put(posKey, ref);
                        if (prevRef != null && !prevRef.id.equals(ref.id)) {
                            logger.warn(TAG + " 订单明细行号重复(数字化后相同): orderId=" + orderId
                                    + ", posKey=" + posKey + ", 已有id=" + prevRef.id + ", 本次id=" + ref.id
                                    + "（保留先查到的 " + prevRef.id + "）");
                            byPos.put(posKey, prevRef);
                        }
                    }
                }
            }
            logger.info(TAG + " 已有明细预查询: orderId数=" + orderIds.size() + " 命中订单数=" + map.size());
        } catch (Exception e) {
            logger.warn(TAG + " 内部XOQL查询已有明细失败", e);
        }
        return map;
    }

    List<Long> queryIds(String xoql) {
        List<Long> ids = new ArrayList<>();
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
                        Object id = records.getJSONObject(i).get("id");
                        if (id != null) {
                            ids.add(Long.parseLong(id.toString()));
                        }
                    }
                }
            }
        } catch (Exception e) {
            logger.warn(TAG + " 内部XOQL查询失败: " + xoql, e);
        }
        return ids;
    }
}
