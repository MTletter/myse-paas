package other.xsy.myse.apis.price;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.service.XoqlService;

import static other.xsy.myse.utils.JsonValues.asLongValue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;

import other.xsy.myse.apis.*;

/** 查询和关联预取；保持原接口处理顺序与异常规则。 */
final class PriceConditionRepository extends PriceConditionSupport {
    private final PriceConditionService context;

    PriceConditionRepository(PriceConditionService context) {
        this.context = context;
    }

    Map<String, ExistingPrice> queryExistingPrices(Set<Long> productIds) {
        Map<String, ExistingPrice> map = new HashMap<>();
        if (productIds == null || productIds.isEmpty()) {
            return map;
        }
        List<Long> list = new ArrayList<>(productIds);
        for (int from = 0; from < list.size(); from += QUERY_BATCH_SIZE) {
            List<Long> part = list.subList(from, Math.min(from + QUERY_BATCH_SIZE, list.size()));
            String xoql = "SELECT id, catelogNumber__c, condTable__c, updatedAt FROM productPrice__c"
                    + " WHERE catelogNumber__c IN (" + context.mapper.buildInClauseIds(part) + ")";
            logger.debug(TAG + " SQL: " + xoql);
            try {
                QueryResult<JSONObject> qr = XoqlService.instance().query(xoql);
                int hit = 0;
                if (qr != null && qr.getRecords() != null) {
                    hit = qr.getRecords().size();
                    for (Object o : qr.getRecords()) {
                        JSONObject j = (JSONObject) o;
                        Long cat = asLongValue(j.get("catelogNumber__c"));
                        Integer condCode = toCondTableCode(j.get("condTable__c"));
                        if (cat == null || condCode == null) {
                            // 订货号或价格表名为空 → 组不成唯一键，不参与匹配
                            continue;
                        }
                        String key = priceKey(cat, condCode);
                        Long id = asLongValue(j.get("id"));
                        if (id == null) {
                            continue;
                        }
                        Long upd = asLongValue(j.get("updatedAt"));
                        long updatedAt = upd == null ? 0L : upd;
                        ExistingPrice cur = map.get(key);
                        if (cur == null) {
                            map.put(key, new ExistingPrice(id, updatedAt, cat, condCode));
                        } else {
                            // 同组合多条：取 updatedAt 最新的（老板 2026-10-22 定），其余不动
                            cur.dupCount++;
                            if (updatedAt > cur.updatedAt) {
                                cur.id = id;
                                cur.updatedAt = updatedAt;
                            }
                            logger.warn(TAG + " 同一订货号+价格表名命中多条已有记录，取 updatedAt 最新的一条: key=" + key
                                    + ", 候选 id=" + id + " updatedAt=" + updatedAt
                                    + "（历史重复数据，共 " + cur.dupCount + " 条）");
                        }
                    }
                }
                logger.info(TAG + " 价格记录预查询(订货号+价格表名): 入参订货号=" + part.size()
                        + " 命中记录=" + hit + " 组合数=" + map.size());
            } catch (Exception e) {
                logger.error(TAG + " 预查询已有价格记录失败: " + e.getMessage(), e);
            }
        }
        return map;
    }

    Map<String, Long> queryProductIds(Set<String> materialNos) {
        Map<String, Long> map = new HashMap<>();
        if (materialNos.isEmpty()) {
            return map;
        }
        List<String> list = new ArrayList<>(materialNos);
        for (int from = 0; from < list.size(); from += QUERY_BATCH_SIZE) {
            List<String> part = list.subList(from, Math.min(from + QUERY_BATCH_SIZE, list.size()));
            String xoql = "SELECT id, productCode__c FROM product WHERE productCode__c IN (" + buildInClause(part) + ")";
            logger.debug(TAG + " SQL: " + xoql);
            try {
                QueryResult<JSONObject> qr = XoqlService.instance().query(xoql);
                if (qr != null && qr.getRecords() != null) {
                    for (Object o : qr.getRecords()) {
                        JSONObject j = (JSONObject) o;
                        String code = j.getString("productCode__c");
                        Object id = j.get("id");
                        if (code != null && id != null) {
                            map.put(code, Long.parseLong(id.toString()));
                        }
                    }
                }
                logger.info(TAG + " 产品预查询: 入参=" + part.size() + " 命中=" + map.size());
            } catch (Exception e) {
                logger.error(TAG + " 预查询产品 id 失败: " + e.getMessage(), e);
            }
        }
        return map;
    }
}
