package other.xsy.myse.apis.push;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.service.XoqlService;
import other.xsy.myse.utils.InternalXoql;
import other.xsy.myse.utils.JsonValues;
import other.xsy.myse.utils.SapReferenceQuery;
import other.xsy.myse.utils.XoqlRecords;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** 报价、订单共用的字段批查。普通关联取最后一条，attr8 按 id 升序取首条。 */
public final class PushQueries {
    private static final Logger logger = LoggerFactory.getLogger();
    public static final int QUERY_BATCH_SIZE = 100;
    private static final int PRODUCT_ORG_PAGE_SIZE = 300;
    private final String tag;

    public PushQueries(String tag) {
        this.tag = tag;
    }

    public Map<String, JSONObject> orders(Set<String> numbers) {
        return query("orderNumberAutoGenerate__c", numbers, "订单预查询",
                "SELECT id, orderNumberAutoGenerate__c, ownerId, purchaseId__c,creator__c FROM order__c",
                Function.identity());
    }

    public Map<String, JSONObject> quotes(Set<String> numbers) {
        return query("quoteNumberAutoGenerate__c", numbers, "源报价单预查询",
                "SELECT id, quoteNumberAutoGenerate__c, ownerId, verifier__c,quoteStatus__c,creatorOne__c,purchaserId__c FROM quote__c",
                Function.identity());
    }

    public Map<String, Long> ids(String entity, String field, Set<String> values) {
        return query(field, values, "预查询 " + entity + "." + field,
                "SELECT id, " + field + " FROM " + entity,
                row -> row.get("id") == null ? null : Long.valueOf(row.get("id").toString()));
    }

    private <T> Map<String, T> query(String field, Set<String> values, String label,
                                     String select, Function<JSONObject, T> read) {
        Map<String, T> matches = new HashMap<>();
        if (values == null || values.isEmpty()) {
            return matches;
        }
        List<String> list = new ArrayList<>(values);
        for (int from = 0; from < list.size(); from += QUERY_BATCH_SIZE) {
            List<String> part = list.subList(from, Math.min(from + QUERY_BATCH_SIZE, list.size()));
            String sql = select + " WHERE " + field + " IN (" + SapReferenceQuery.quotedLiterals(part) + ")";
            logger.debug(tag + " SQL: " + sql);
            try {
                QueryResult<JSONObject> result = XoqlService.instance().query(sql);
                if (result != null && result.getRecords() != null) {
                    for (JSONObject row : result.getRecords()) {
                        if (row == null || row.get(field) == null) {
                            continue;
                        }
                        T value = read.apply(row);
                        if (value != null) {
                            matches.put(row.getString(field), value);
                        }
                    }
                }
                logger.info(tag + " " + label + ": 入参=" + part.size() + " 命中=" + matches.size());
            } catch (Exception e) {
                logger.error(tag + " " + label + "失败: " + e.getMessage(), e);
            }
        }
        return matches;
    }

    /** 销售组织 id → (产品 id → 限制价格)。查询失败返回 null，调用方保留原 attr8。 */
    public Map<Long, Map<Long, String>> priceRestrictions(Collection<Long> productIds,
                                                           Collection<Long> salesOrgIds) {
        Map<Long, Map<Long, String>> prices = new HashMap<>();
        if (productIds.isEmpty() || salesOrgIds.isEmpty()) {
            return prices;
        }
        List<Long> products = new ArrayList<>(new LinkedHashSet<>(productIds));
        String orgs = SapReferenceQuery.joinIds(new LinkedHashSet<>(salesOrgIds));
        try {
            for (int from = 0; from < products.size(); from += QUERY_BATCH_SIZE) {
                List<Long> part = products.subList(from, Math.min(from + QUERY_BATCH_SIZE, products.size()));
                String sql = "SELECT id, product__c, salesOrg__c, priceRestriction__c FROM productOrg__c"
                        + " WHERE product__c IN (" + SapReferenceQuery.joinIds(part) + ")"
                        + " AND salesOrg__c IN (" + orgs + ")"
                        + " AND (distriStatus__c IS NULL OR distriStatus__c = '') ORDER BY id";
                for (int offset = 0; ; offset += PRODUCT_ORG_PAGE_SIZE) {
                    String pageSql = sql + " LIMIT " + offset + ", " + PRODUCT_ORG_PAGE_SIZE;
                    logger.debug(tag + " attr8 产品销售组织查询: " + pageSql);
                    JSONArray rows = XoqlRecords.documents(JSON.parseObject(InternalXoql.request(pageSql)));
                    if (rows == null) {
                        throw new IllegalStateException("产品销售组织查询响应缺少 records");
                    }
                    indexRestrictions(rows, prices);
                    if (rows.size() < PRODUCT_ORG_PAGE_SIZE) {
                        break;
                    }
                }
            }
            int matched = prices.values().stream().mapToInt(Map::size).sum();
            logger.info(tag + " attr8 预查询完成: 产品数=" + products.size() + ", 命中组合数=" + matched);
            return prices;
        } catch (Exception e) {
            logger.error(tag + " attr8 产品销售组织查询失败，跳过 attr8 写入", e);
            return null;
        }
    }

    private void indexRestrictions(JSONArray rows, Map<Long, Map<Long, String>> prices) {
        for (int i = 0; i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            Long productId = JsonValues.readLookupId(row, "product__c");
            Long salesOrgId = JsonValues.readLookupId(row, "salesOrg__c");
            if (productId == null || salesOrgId == null) {
                continue;
            }
            Map<Long, String> byProduct = prices.computeIfAbsent(salesOrgId, id -> new HashMap<>());
            // 首条价格限制即使为空，也不能被后续同产品、同组织记录覆盖。
            if (!byProduct.containsKey(productId)) {
                byProduct.put(productId, row.getString("priceRestriction__c"));
            }
        }
    }
}
