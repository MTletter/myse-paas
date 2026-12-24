package other.xsy.myse.apis.delivery;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.exception.ApiEntityServiceException;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.model.XObject;
import com.rkhd.platform.sdk.service.XObjectService;
import other.xsy.myse.utils.SapReferenceQuery;
import other.xsy.myse.utils.SapPagedQuery;
import other.xsy.myse.utils.JsonValues;
import static other.xsy.myse.utils.JsonValues.getItems;

import other.xsy.myse.apis.delivery.DeliveryNoteData.RefCache;

/** 发货单的预取缓存、关联反查及快照查询；不执行写操作。 */
public final class DeliveryNoteRepository {
    private static final Logger logger = LoggerFactory.getLogger();
    private static final int BATCH_SIZE = 200;
    private static final int PAGE_LIMIT = 300;
    private static final int MAX_FETCH_ROWS = 500000;

    public RefCache prefetch(List<JSONObject> containers) {
        RefCache cache = new RefCache();
        Set<String> dnNumbers = new LinkedHashSet<>();
        Set<String> vkorgs = new LinkedHashSet<>();
        Set<String> kunrgs = new LinkedHashSet<>();
        List<String> regionCodes = new ArrayList<>();
        Set<String> matNos = new LinkedHashSet<>();
        Set<String> orderNos = new LinkedHashSet<>();

        // ===== 1. 扫描整批报文，收集所有待反查的 key =====
        for (JSONObject container : containers) {
            String dn = JsonValues.trimToNull(JsonValues.asString(container, "E_DOCNUMBER"));
            if (dn != null) {
                dnNumbers.add(dn.trim());
            }
            JSONObject hdr = container.getJSONObject("T_DELIVERY_HDR");
            if (hdr != null) {
                String v = JsonValues.trimToNull(JsonValues.asString(hdr, "VKORG"));
                if (v != null) {
                    vkorgs.add(v.trim());
                }
                // 客户号：原值 + 去前导零两种形式都查
                String kunnr = JsonValues.trimToNull(JsonValues.asString(hdr, "KUNNR"));
                if (kunnr != null) {
                    kunrgs.add(kunnr.trim());
                    String stripped = kunnr.trim().replaceFirst("^0+", "");
                    if (!stripped.isEmpty() && !stripped.equals(kunnr.trim())) {
                        kunrgs.add(stripped);
                    }
                }
                // 省份代码：原值 / 去零 / 左补零 3 位都查
                String region = JsonValues.trimToNull(JsonValues.asString(hdr, "REGION"));
                if (region != null) {
                    addCandidate(regionCodes, region.trim());
                    String stripped = region.trim().replaceFirst("^0+", "");
                    addCandidate(regionCodes, stripped);
                    addCandidate(regionCodes, padProvinceCode(region.trim()));
                    addCandidate(regionCodes, padProvinceCode(stripped));
                }
            }
            JSONArray lines = getItems(container, "T_DELIVERY_LINE");
            if (lines != null) {
                for (int i = 0; i < lines.size(); i++) {
                    JSONObject item = lines.getJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    String m = JsonValues.trimToNull(JsonValues.asString(item, "CATALOGNUMBER"));
                    if (m != null) {
                        matNos.add(m.trim());
                    }
                    String o = JsonValues.trimToNull(JsonValues.asString(item, "ORDERNUMBER"));
                    if (o != null) {
                        orderNos.add(o.trim());
                    }
                }
            }
            JSONArray packs = getItems(container, "T_PACKINGLIST");
            if (packs != null) {
                for (int i = 0; i < packs.size(); i++) {
                    JSONObject item = packs.getJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    String m = JsonValues.trimToNull(JsonValues.asString(item, "CATALOGNUMBER"));
                    if (m != null) {
                        matNos.add(m.trim());
                    }
                }
            }
        }

        // ===== 2. 各类对象批量反查（每类独立降级：某类失败只影响该类）=====
        cache.deliveryByNo = prefetchOrKeep(cache, "delivery__c", "delivery__c",
                () -> batchResolveByField("delivery__c", "delivery__c", dnNumbers), cache.deliveryByNo, "MYSE-17 预取DN号失败，该类退回实时查询");
        cache.saleorgByName = prefetchOrKeep(cache, "saleorg__c", "name",
                () -> batchResolveByField("saleorg__c", "name", vkorgs), cache.saleorgByName, "MYSE-17 预取销售组织失败，该类退回实时查询");
        cache.accountByKunnr = prefetchOrKeep(cache, "account", "kunnr__c",
                () -> batchResolveByField("account", "kunnr__c", kunrgs), cache.accountByKunnr, "MYSE-17 预取客户号失败，该类退回实时查询");
        cache.productByCode = prefetchOrKeep(cache, "product", "productCode__c",
                () -> batchResolveByField("product", "productCode__c", matNos), cache.productByCode, "MYSE-17 预取货号失败，该类退回实时查询");
        cache.orderByNo = prefetchOrKeep(cache, "order__c", "orderNumberAutoGenerate__c",
                () -> batchResolveByField("order__c", "orderNumberAutoGenerate__c", orderNos), cache.orderByNo, "MYSE-17 预取订单号失败，该类退回实时查询");
        cache.provinceByCode = prefetchOrKeep(cache, "region__c", "provinceCode__c",
                () -> batchLoadProvinceNames(regionCodes), cache.provinceByCode, "MYSE-17 预取省份失败，该类退回实时查询");
        // 发运地点是主数据（全量小表），直接全量取一次，按代码匹配描述
        cache.shippingPointByCode = loadShippingPointDescMap();
        // 二次批量：依赖上面查到的订单 id / 发货单 id
        cache.orderPosByOrder = prefetchOrKeep(cache, "orderDetail__c", "posicion__c",
                () -> batchLoadOrderPositions(cache.orderByNo.values()), cache.orderPosByOrder, "MYSE-17 预取订单明细行失败，该类退回按订单整单查询");
        try {
            batchLoadDeliveryChildren(cache);
        } catch (Exception e) {
            logger.error("MYSE-17 预取发货子表明细失败，该类退回实时查询", e);
            cache.markFailed("deliveryDetail__c", "delivery__c");
        }
        try {
            batchLoadDeleteSnapshots(cache);
        } catch (Exception e) {
            logger.error("MYSE-17 预取删除留存快照失败，退回逐单查询", e);
            cache.markFailed("delivery__c", "snapshot");
        }

        logger.info("MYSE-17 批量预取完成: DN号=" + dnNumbers.size() + " 销售组织=" + vkorgs.size()
                + " 客户号=" + kunrgs.size() + " 省份代码=" + regionCodes.size()
                + " 货号=" + matNos.size() + " 订单号=" + orderNos.size()
                + " 降级实时查询=" + cache.disabled);
        return cache;
    }

    private Map<String, Long> batchResolveByField(String entity, String field, Collection<String> values) {
        return SapReferenceQuery.resolveByField(entity, field, values, BATCH_SIZE, this::queryAll,
                JsonValues::readLookupId);
    }

    private Map<String, String> batchLoadProvinceNames(Collection<String> codes) {
        Map<String, String> out = new HashMap<>();
        if (codes == null || codes.isEmpty()) {
            return out;
        }
        List<String> list = new ArrayList<>(codes);
        for (int i = 0; i < list.size(); i += BATCH_SIZE) {
            List<String> part = list.subList(i, Math.min(i + BATCH_SIZE, list.size()));
            StringBuilder sb = new StringBuilder();
            for (String v : part) {
                if (sb.length() > 0) {
                    sb.append(",");
                }
                sb.append("'").append(JsonValues.escape(v)).append("'");
            }
            String sql = "SELECT provinceCode__c, provinceName__c FROM region__c"
                    + " WHERE provinceCode__c IN (" + sb + ")";
            for (JSONObject rec : queryAll(sql)) {
                if (rec == null) {
                    continue;
                }
                Object code = rec.get("provinceCode__c");
                Object name = rec.get("provinceName__c");
                if (code != null && name != null) {
                    String k = code.toString().trim();
                    if (!k.isEmpty() && !out.containsKey(k)) {
                        out.put(k, name.toString());
                    }
                }
            }
        }
        return out;
    }

    /** 全量加载发运地点主数据：name（代码，大写） → shipToDesc__c（描述）。失败返回空 map，调用方保留 SAP 原值。 */
    private Map<String, String> loadShippingPointDescMap() {
        Map<String, String> map = new HashMap<>();
        try {
            String sql = "SELECT id, name, shipToDesc__c FROM shippingPoint__c";
            for (JSONObject rec : queryAll(sql)) {
                if (rec == null) {
                    continue;
                }
                String name = JsonValues.trimToNull(JsonValues.asString(rec, "name"));
                String desc = JsonValues.trimToNull(JsonValues.asString(rec, "shipToDesc__c"));
                if (name != null && desc != null) {
                    map.put(name.toUpperCase(Locale.ROOT), desc);
                }
            }
            logger.info("MYSE-17 发运地点主数据: shippingPoint__c 命中描述 " + map.size() + " 个");
        } catch (Exception e) {
            logger.error("MYSE-17 预取发运地点描述失败，发运地点将保留 SAP 原值", e);
        }
        return map;
    }

    private Map<Long, Map<String, Long>> batchLoadOrderPositions(Collection<Long> orderIds) {
        return SapReferenceQuery.orderPositions(orderIds, BATCH_SIZE, this::queryAll,
                JsonValues::readLookupId);
    }

    private void batchLoadDeliveryChildren(RefCache cache) {
        List<Long> deliveryIds = new ArrayList<>(new LinkedHashSet<>(cache.deliveryByNo.values()));
        if (deliveryIds.isEmpty()) {
            return;
        }
        for (int i = 0; i < deliveryIds.size(); i += BATCH_SIZE) {
            List<Long> part = deliveryIds.subList(i, Math.min(i + BATCH_SIZE, deliveryIds.size()));
            String inIds = joinIds(part);

            // 明细 id + 关联的订单明细 id
            String detailSql = "SELECT id, delivery__c, orderLineNumber__c FROM deliveryDetail__c"
                    + " WHERE delivery__c IN (" + inIds + ")";
            for (JSONObject rec : queryAll(detailSql)) {
                if (rec == null) {
                    continue;
                }
                Long id = JsonValues.readLookupId(rec, "id");
                Long deliveryId = JsonValues.readLookupId(rec, "delivery__c");
                if (id == null || deliveryId == null) {
                    continue;
                }
                cache.detailIdsByDelivery.computeIfAbsent(deliveryId, k -> new ArrayList<>()).add(id);
                Long odId = JsonValues.readLookupId(rec, "orderLineNumber__c");
                if (odId != null) {
                    cache.linkedOrderDetailByDelivery
                            .computeIfAbsent(deliveryId, k -> new LinkedHashSet<>()).add(odId);
                }
            }

            // 装箱明细 id
            String packingSql = "SELECT id, delivery__c FROM packingDetail__c WHERE delivery__c IN (" + inIds + ")";
            for (JSONObject rec : queryAll(packingSql)) {
                if (rec == null) {
                    continue;
                }
                Long id = JsonValues.readLookupId(rec, "id");
                Long deliveryId = JsonValues.readLookupId(rec, "delivery__c");
                if (id == null || deliveryId == null) {
                    continue;
                }
                cache.packingIdsByDelivery.computeIfAbsent(deliveryId, k -> new ArrayList<>()).add(id);
            }
        }
    }

    private void batchLoadDeleteSnapshots(RefCache cache) {
        List<Long> deliveryIds = new ArrayList<>(new LinkedHashSet<>(cache.deliveryByNo.values()));
        if (deliveryIds.isEmpty()) {
            return;
        }
        for (int i = 0; i < deliveryIds.size(); i += BATCH_SIZE) {
            List<Long> part = deliveryIds.subList(i, Math.min(i + BATCH_SIZE, deliveryIds.size()));
            String inIds = joinIds(part);

            // 主记录快照（每单一条）
            for (JSONObject rec : queryAll("SELECT * FROM delivery__c WHERE id IN (" + inIds + ")")) {
                if (rec == null) {
                    continue;
                }
                Long id = JsonValues.readLookupId(rec, "id");
                if (id != null) {
                    cache.deliverySnapshotJson.put(id, JSON.toJSONString(rec));
                }
            }
            loadChildSnapshots("deliveryDetail__c", inIds, cache.detailSnapshotJson);
            loadChildSnapshots("packingDetail__c", inIds, cache.packingSnapshotJson);
        }
    }

    String queryRowsToJson(String xoql) {
        try {
            JSONArray records = new JSONArray();
            records.addAll(queryAll(xoql));
            return records.toJSONString();
        } catch (Exception e) {
            logger.warn("MYSE-17 删除留存查询失败: " + xoql, e);
        }
        return "[]";
    }

    List<JSONObject> queryAll(String baseSql) {
        return SapPagedQuery.queryAll(baseSql, PAGE_LIMIT, MAX_FETCH_ROWS, "MYSE-17", logger);
    }

    private List<Long> queryIds(String xoql) {
        List<Long> ids = new ArrayList<>();
        try {
            for (JSONObject rec : queryAll(xoql)) {
                if (rec == null) {
                    continue;
                }
                Long id = JsonValues.readLookupId(rec, "id");
                if (id != null) {
                    ids.add(id);
                }
            }
        } catch (Exception e) {
            logger.warn("MYSE-17 内部XOQL查询失败: " + xoql, e);
        }
        return ids;
    }

    private JSONArray queryRecords(String xoql) {
        try {
            JSONArray records = new JSONArray();
            records.addAll(queryAll(xoql));
            return records;
        } catch (Exception e) {
            logger.warn("MYSE-17 内部XOQL查询失败: " + xoql, e);
        }
        return null;
    }

    Long resolveByField(String entity, String field, String value, RefCache cache) {
        if (value == null) {
            return null;
        }
        if (cache != null && !cache.disabled) {
            Map<String, Long> map = cache.mapFor(entity, field);
            if (map != null) {
                // 批量查过没有就是没有 → 直接返回，不再二次查询
                return map.get(value.trim());
            }
        }
        try {
            String xoql = "SELECT id FROM " + entity + " WHERE " + field + " = '" + JsonValues.escape(value) + "'";
            List<Long> ids = queryIds(xoql);
            if (!ids.isEmpty()) {
                return ids.get(0);
            }
        } catch (Exception e) {
            logger.warn("MYSE-17 反查失败 entity=" + entity + " " + field + "=" + value, e);
        }
        return null;
    }

    Long findDeliveryIdByNumber(String dnNumber, RefCache cache) throws ApiEntityServiceException {
        if (cache != null && !cache.disabled) {
            // 批量查过没有就是没有 → 不再二次查询
            return cache.deliveryByNo.get(dnNumber == null ? null : dnNumber.trim());
        }
        String sql="SELECT id FROM delivery__c WHERE delivery__c = '" + JsonValues.escape(dnNumber) + "'";
        QueryResult<XObject> res=XObjectService.instance().query(sql,true);
        List<Long> ids = new ArrayList<>();
        for (XObject record : res.getRecords()) {
            ids.add(record.getId());
        }
        return ids.isEmpty() ? null : ids.get(0);
    }

    Long vkorgIdByNumber(String vkorg, RefCache cache) {
        if (cache != null && !cache.disabled) {
            // 批量查过没有就是没有 → 不再二次查询
            return cache.saleorgByName.get(vkorg == null ? null : vkorg.trim());
        }
        List<Long> ids = queryIds("SELECT id FROM saleorg__c WHERE name = '" + JsonValues.escape(vkorg) + "'");
        return ids.isEmpty() ? null : ids.get(0);
    }

    Long findAccountIdByKunnr(String kunnr, RefCache cache) {
        if (kunnr == null || kunnr.isEmpty()) {
            return null;
        }
        if (cache != null && !cache.disabled) {
            // 预取时已把「原值 + 去前导零」两种形式都放进缓存
            Long cached = cache.accountByKunnr.get(kunnr.trim());
            if (cached != null) {
                return cached;
            }
            String stripped = kunnr.trim().replaceFirst("^0+", "");
            if (!stripped.isEmpty()) {
                cached = cache.accountByKunnr.get(stripped);
            }
            return cached;
        }
        StringBuilder in = new StringBuilder("'").append(JsonValues.escape(kunnr)).append("'");
        String stripped = kunnr.replaceFirst("^0+", "");
        if (!stripped.isEmpty() && !stripped.equals(kunnr)) {
            in.append(",'").append(JsonValues.escape(stripped)).append("'");
        }
        try {
            List<Long> ids = queryIds("SELECT id FROM account WHERE kunnr__c IN (" + in + ")");
            if (!ids.isEmpty()) {
                return ids.get(0);
            }
        } catch (Exception e) {
            logger.warn("MYSE-17 按客户号反查账户失败 KUNNR=" + kunnr, e);
        }
        return null;
    }

    String findProvinceNameByCode(String code, RefCache cache) {
        if (code == null) {
            return null;
        }
        if (cache != null && !cache.disabled) {
            // 预取时已把「原值 / 去零 / 左补零3位」四种候选都放进缓存
            for (String c : provinceCandidates(code)) {
                String name = cache.provinceByCode.get(c);
                if (name != null && !name.trim().isEmpty()) {
                    return name;
                }
            }
            // 批量查过没有就是没有 → 不再二次查询
            return null;
        }
        // 无预取上下文（不按批处理时的单张调用）→ 实时查一次
        List<String> candidates = new ArrayList<>();
        addCandidate(candidates, code);
        String stripped = code.replaceFirst("^0+", "");
        addCandidate(candidates, stripped);
        addCandidate(candidates, padProvinceCode(code));
        addCandidate(candidates, padProvinceCode(stripped));
        for (String c : candidates) {
            JSONArray records = queryRecords("SELECT provinceName__c FROM region__c"
                    + " WHERE provinceCode__c = '" + JsonValues.escape(c) + "'");
            if (records != null && records.size() > 0) {
                String name = JsonValues.trimToNull(JsonValues.asString(records.getJSONObject(0).get("provinceName__c")));
                if (name != null) {
                    return name;
                }
            }
        }
        return null;
    }

    Long resolveOrderDetailByLine(Long orderId, String lineNo, RefCache cache) {
        if (lineNo == null) {
            return null;
        }
        if (cache != null && !cache.disabled) {
            Map<String, Long> posMap = cache.orderPosByOrder.get(orderId);
            if (posMap == null) {
                return null;   // 该订单下没有明细行（预取已覆盖全批）
            }
            for (String c : orderLineCandidates(lineNo)) {
                Long id = posMap.get(c);
                if (id != null) {
                    return id;
                }
            }
            // 批量查过没有就是没有 → 不再二次查询
            return null;
        }
        // 无预取上下文（不按批处理时的单张调用）→ 实时查一次
        StringBuilder in = new StringBuilder("'").append(JsonValues.escape(lineNo)).append("'");
        if (lineNo.matches("\\d+") && lineNo.length() < 5) {
            in.append(",'").append(String.format("%05d", Integer.parseInt(lineNo))).append("'");
        }
        String xoql = "SELECT id FROM orderDetail__c WHERE order__c = " + orderId
                + " AND posicion__c IN (" + in + ")";
        List<Long> ids = queryIds(xoql);
        return ids.isEmpty() ? null : ids.get(0);
    }

    List<Long> childIdsOf(Long deliveryId, String childEntity, RefCache cache, boolean isNew) {
        if (isNew) {
            return Collections.emptyList();
        }
        if (cache != null && !cache.disabled) {
            List<Long> cached = "packingDetail__c".equals(childEntity)
                    ? cache.packingIdsByDelivery.get(deliveryId)
                    : cache.detailIdsByDelivery.get(deliveryId);
            if (cached != null) {
                return cached;
            }
        }
        return queryIds("SELECT id FROM " + childEntity + " WHERE delivery__c = " + deliveryId);
    }

    Set<Long> queryLinkedOrderDetailIds(Long deliveryId, RefCache cache) {
        Set<Long> ids = new LinkedHashSet<>();
        if (cache != null && !cache.disabled) {
            Set<Long> cached = cache.linkedOrderDetailByDelivery.get(deliveryId);
            if (cached != null) {
                return cached;
            }
            return ids;
        }
        JSONArray records = queryRecords("SELECT orderLineNumber__c FROM deliveryDetail__c WHERE delivery__c = " + deliveryId);
        if (records == null) {
            return ids;
        }
        for (int i = 0; i < records.size(); i++) {
            Long odId = JsonValues.readLookupId(records.getJSONObject(i), "orderLineNumber__c");
            if (odId != null) {
                ids.add(odId);
            }
        }
        return ids;
    }

    private List<String> provinceCandidates(String code) {
        List<String> candidates = new ArrayList<>();
        addCandidate(candidates, code);
        String stripped = code == null ? null : code.replaceFirst("^0+", "");
        addCandidate(candidates, stripped);
        addCandidate(candidates, padProvinceCode(code));
        addCandidate(candidates, padProvinceCode(stripped));
        return candidates;
    }

    private List<String> orderLineCandidates(String lineNo) {
        List<String> candidates = new ArrayList<>();
        addCandidate(candidates, lineNo);
        if (lineNo != null && lineNo.matches("\\d+") && lineNo.length() < 5) {
            addCandidate(candidates, String.format("%05d", Integer.parseInt(lineNo)));
        }
        return candidates;
    }

    private String padProvinceCode(String s) {
        if (s == null || s.isEmpty() || s.length() >= 3 || !s.matches("\\d+")) {
            return s;
        }
        StringBuilder b = new StringBuilder(s);
        while (b.length() < 3) {
            b.insert(0, '0');
        }
        return b.toString();
    }

    private void addCandidate(List<String> list, String s) {
        if (s != null && !s.isEmpty() && !list.contains(s)) {
            list.add(s);
        }
    }

    static String joinIds(List<Long> ids) {
        return SapReferenceQuery.joinIds(ids);
    }
    /** 某类预取失败时保留该类原缓存，记录原降级标记及日志。 */
    private <T> T prefetchOrKeep(RefCache cache, String entity, String field,
                                java.util.function.Supplier<T> query, T current, String failureMessage) {
        try {
            return query.get();
        } catch (Exception e) {
            logger.error(failureMessage, e);
            cache.markFailed(entity, field);
            return current;
        }
    }
    /** 按发货单分组序列化，空分组不新增缓存项，保留后续实时查询回退。 */
    private void loadChildSnapshots(String entity, String inIds, Map<Long, String> snapshots) {
        Map<Long, List<JSONObject>> grouped = new LinkedHashMap<>();
        for (JSONObject record : queryAll("SELECT * FROM " + entity + " WHERE delivery__c IN (" + inIds + ")")) {
            if (record == null) {
                continue;
            }
            Long deliveryId = JsonValues.readLookupId(record, "delivery__c");
            if (deliveryId != null) {
                grouped.computeIfAbsent(deliveryId, key -> new ArrayList<>()).add(record);
            }
        }
        for (Map.Entry<Long, List<JSONObject>> entry : grouped.entrySet()) {
            snapshots.put(entry.getKey(), JSON.toJSONString(entry.getValue()));
        }
    }
}
