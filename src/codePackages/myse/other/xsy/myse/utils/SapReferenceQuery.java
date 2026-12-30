package other.xsy.myse.utils;

import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.BiFunction;
import java.util.function.Function;

/** SAP 入站接口的批量关联预取。查询执行与 id 解析由调用方提供。 */
public final class SapReferenceQuery {
    private SapReferenceQuery() {
    }

    /** 按字段反查 id：保留输入顺序，重复字段值取第一条，空 key 不入缓存。 */
    public static Map<String, Long> resolveByField(String entity, String field, Collection<String> values,
            int batchSize, Function<String, List<JSONObject>> query,
            BiFunction<JSONObject, String, Long> readId) {
        Map<String, Long> out = new HashMap<>();
        if (values == null || values.isEmpty()) {
            return out;
        }
        List<String> list = new ArrayList<>(values);
        for (int i = 0; i < list.size(); i += batchSize) {
            List<String> part = list.subList(i, Math.min(i + batchSize, list.size()));
            String sql = "SELECT id, " + field + " FROM " + entity
                    + " WHERE " + field + " IN (" + quotedValues(part) + ")";
            for (JSONObject rec : query.apply(sql)) {
                if (rec == null) {
                    continue;
                }
                Long id = readId.apply(rec, "id");
                Object value = rec.get(field);
                if (id != null && value != null) {
                    String key = value.toString().trim();
                    if (!key.isEmpty() && !out.containsKey(key)) {
                        out.put(key, id);
                    }
                }
            }
        }
        return out;
    }

    /** 订单 id → (行号 → 订单明细 id)，同订单同行号保留第一次命中的记录。 */
    public static Map<Long, Map<String, Long>> orderPositions(Collection<Long> orderIds,
            int batchSize, Function<String, List<JSONObject>> query,
            BiFunction<JSONObject, String, Long> readId) {
        Map<Long, Map<String, Long>> out = new HashMap<>();
        if (orderIds == null || orderIds.isEmpty()) {
            return out;
        }
        List<Long> ids = new ArrayList<>(new LinkedHashSet<>(orderIds));
        for (int i = 0; i < ids.size(); i += batchSize) {
            List<Long> part = ids.subList(i, Math.min(i + batchSize, ids.size()));
            String sql = "SELECT id, order__c, posicion__c FROM orderDetail__c WHERE order__c IN ("
                    + joinIds(part) + ")";
            for (JSONObject rec : query.apply(sql)) {
                if (rec == null) {
                    continue;
                }
                Long id = readId.apply(rec, "id");
                Long orderId = readId.apply(rec, "order__c");
                Object pos = rec.get("posicion__c");
                if (id == null || orderId == null || pos == null) {
                    continue;
                }
                out.computeIfAbsent(orderId, k -> new HashMap<>())
                        .putIfAbsent(pos.toString().trim(), id);
            }
        }
        return out;
    }

    /** SDK XOQL 的双单引号转义，与内部查询的反斜杠转义分开。 */
    public static String escapeLiteral(String value) {
        return value == null ? null : value.replace("'", "''");
    }

    public static String quotedLiterals(Collection<String> values) {
        StringJoiner joined = new StringJoiner(",");
        for (String value : values) {
            joined.add("'" + (value == null ? "" : escapeLiteral(value)) + "'");
        }
        return joined.toString();
    }

    /** 与 JsonValues.escape 使用同一转义规则，不与双单引号转义的查询混用。 */
    public static String quotedValues(Collection<String> values) {
        StringBuilder sql = new StringBuilder();
        for (String value : values) {
            if (sql.length() > 0) {
                sql.append(",");
            }
            sql.append("'").append(JsonValues.escape(value)).append("'");
        }
        return sql.toString();
    }

    public static String joinIds(Collection<Long> ids) {
        StringBuilder sql = new StringBuilder();
        for (Long id : ids) {
            if (sql.length() > 0) {
                sql.append(",");
            }
            sql.append(id);
        }
        return sql.toString();
    }
}
