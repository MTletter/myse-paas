package other.xsy.myse.apis.invoice;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import other.xsy.myse.utils.SapReferenceQuery;
import other.xsy.myse.utils.SapPagedQuery;
import static other.xsy.myse.utils.JsonValues.getSingleObject;
import static other.xsy.myse.utils.JsonValues.getItems;

import static other.xsy.myse.utils.JsonValues.trimToNull;
import static other.xsy.myse.utils.JsonValues.asLong;
import static other.xsy.myse.utils.JsonValues.escape;
import static other.xsy.myse.utils.JsonValues.asString;

import java.util.*;

import other.xsy.myse.apis.*;

/** 查询和关联预取；保持原接口处理顺序与异常规则。 */
final class InvoiceRepository extends InvoiceSupport {
    private final InvoiceService context;

    InvoiceRepository(InvoiceService context) {
        this.context = context;
    }

    RefCache prefetch(List<JSONObject> containers) {
        RefCache cache = new RefCache();
        Set<String> invNumbers = new LinkedHashSet<>();
        Set<String> deliveryNos = new LinkedHashSet<>();
        Set<String> vkorgs = new LinkedHashSet<>();
        Set<String> kunrgs = new LinkedHashSet<>();
        Set<String> matNos = new LinkedHashSet<>();
        Set<String> orderNos = new LinkedHashSet<>();

        // ===== 1. 扫描整批报文，收集所有待反查的 key =====
        for (JSONObject container : containers) {
            String invNumber = trimToNull(asString(container, "E_DOCNUMBER"));
            if (invNumber != null) {
                invNumbers.add(invNumber.trim());
            }
            String kunrg = trimToNull(asString(container, "E_KUNRG"));
            if (kunrg != null) {
                // 与 resolveByField 的口径保持一致：客户号去前导零后反查
                kunrgs.add(normalizeKey("account", "kunnr__c", kunrg));
            }
            JSONObject hdr = getSingleObject(container, "T_CABS_FAC");
            if (hdr != null) {
                String d = trimToNull(asString(hdr, "DELIVERYNOTEID"));
                if (d != null) {
                    deliveryNos.add(d.trim());
                }
                String v = trimToNull(asString(hdr, "VKORG"));
                if (v != null) {
                    vkorgs.add(v.trim());
                }
            }
            JSONArray items = getItems(container, "T_POS_FACMYSEDV");
            if (items != null) {
                for (int i = 0; i < items.size(); i++) {
                    JSONObject item = items.getJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    String m = trimToNull(asString(item, "MATNR"));
                    if (m != null) {
                        matNos.add(m.trim());
                    }
                    String o = trimToNull(asString(item, "ORDERNUMBER"));
                    if (o != null) {
                        orderNos.add(o.trim());
                    }
                    String s = trimToNull(asString(item, "SHIPNUMBER"));
                    if (s != null) {
                        deliveryNos.add(s.trim());
                    }
                }
            }
        }

        // ===== 2. 各类对象批量反查（每类独立降级：某类失败只影响该类）=====
        // 2.1 发票号 → id
        try {
            cache.invoiceByName = batchResolveByField("proformaInvoice__c", "name", invNumbers);
        } catch (Exception e) {
            logger.error("MYSE-16 预取发票号失败，该类退回实时查询", e);
            cache.markFailed("proformaInvoice__c", "name");
        }
        // 2.2 发货单号 → id
        try {
            cache.deliveryByNo = batchResolveByField("delivery__c", "delivery__c", deliveryNos);
        } catch (Exception e) {
            logger.error("MYSE-16 预取发货单号失败，该类退回实时查询", e);
            cache.markFailed("delivery__c", "delivery__c");
        }
        // 2.3 销售组织 → id
        try {
            cache.saleorgByName = batchResolveByField("saleorg__c", "name", vkorgs);
        } catch (Exception e) {
            logger.error("MYSE-16 预取销售组织失败，该类退回实时查询", e);
            cache.markFailed("saleorg__c", "name");
        }
        // 2.4 客户号 → id
        try {
            cache.accountByKunnr = batchResolveByField("account", "kunnr__c", kunrgs);
        } catch (Exception e) {
            logger.error("MYSE-16 预取客户号失败，该类退回实时查询", e);
            cache.markFailed("account", "kunnr__c");
        }
        // 2.5 物料号 → id
        try {
            cache.productByCode = batchResolveByField("product", "productCode__c", matNos);
        } catch (Exception e) {
            logger.error("MYSE-16 预取物料号失败，该类退回实时查询", e);
            cache.markFailed("product", "productCode__c");
        }
        // 2.6 销售订单号 → id
        try {
            cache.orderByNo = batchResolveByField("order__c", "orderNumberAutoGenerate__c", orderNos);
        } catch (Exception e) {
            logger.error("MYSE-16 预取销售订单号失败，该类退回实时查询", e);
            cache.markFailed("order__c", "orderNumberAutoGenerate__c");
        }
        // 2.7 订单明细行：按订单 id 批量查（再按行号在内存里匹配）
        try {
            cache.orderPosByOrder = batchLoadOrderPositions(cache.orderByNo.values());
        } catch (Exception e) {
            logger.error("MYSE-16 预取订单明细行失败，该类退回按订单整单查询", e);
            cache.markFailed("orderDetail__c", "posicion__c");
        }
        // 2.8 发票子表明细：按已存在的发票 id 批量查（整组替换时删旧明细）
        try {
            cache.childIdsByInvoice = batchLoadChildIds(cache.invoiceByName.values());
        } catch (Exception e) {
            logger.error("MYSE-16 预取发票子表明细失败，该类退回实时查询", e);
            cache.markFailed("proformaInvoiceDetail__c", "proformaInvoiceId__c");
        }

        logger.info("MYSE-16 批量预取完成: 发票号=" + invNumbers.size() + " 发货单号=" + deliveryNos.size()
                + " 销售组织=" + vkorgs.size() + " 客户=" + kunrgs.size()
                + " 物料号=" + matNos.size() + " 订单号=" + orderNos.size()
                + " 降级实时查询=" + cache.disabled);
        return cache;
    }

    Map<String, Long> batchResolveByField(String entity, String field, Collection<String> values) {
        return SapReferenceQuery.resolveByField(entity, field, values, BATCH_SIZE, this::queryAll,
                (row, key) -> asLong(row.get(key)));
    }

    Map<Long, Map<String, Long>> batchLoadOrderPositions(Collection<Long> orderIds) {
        return SapReferenceQuery.orderPositions(orderIds, BATCH_SIZE, this::queryAll,
                (row, key) -> asLong(row.get(key)));
    }

    Map<Long, List<Long>> batchLoadChildIds(Collection<Long> invoiceIds) {
        Map<Long, List<Long>> out = new HashMap<>();
        if (invoiceIds == null || invoiceIds.isEmpty()) {
            return out;
        }
        List<Long> ids = new ArrayList<>(new LinkedHashSet<>(invoiceIds));
        for (int i = 0; i < ids.size(); i += BATCH_SIZE) {
            List<Long> part = ids.subList(i, Math.min(i + BATCH_SIZE, ids.size()));
            StringBuilder sb = new StringBuilder();
            for (Long id : part) {
                if (sb.length() > 0) {
                    sb.append(",");
                }
                sb.append(id);
            }
            String sql = "SELECT id, proformaInvoiceId__c FROM proformaInvoiceDetail__c"
                    + " WHERE proformaInvoiceId__c IN (" + sb + ")";
            for (JSONObject rec : queryAll(sql)) {
                if (rec == null) {
                    continue;
                }
                Long id = asLong(rec.get("id"));
                Long invoiceId = asLong(rec.get("proformaInvoiceId__c"));
                if (id == null || invoiceId == null) {
                    continue;
                }
                out.computeIfAbsent(invoiceId, k -> new ArrayList<>()).add(id);
            }
        }
        return out;
    }

    List<JSONObject> queryAll(String baseSql) {
        return SapPagedQuery.queryAll(baseSql, PAGE_LIMIT, MAX_FETCH_ROWS, "MYSE-16", logger);
    }

    List<Long> queryIds(String xoql) {
        List<Long> ids = new ArrayList<>();
        try {
            for (JSONObject rec : queryAll(xoql)) {
                if (rec == null) {
                    continue;
                }
                Long id = asLong(rec.get("id"));
                if (id != null) {
                    ids.add(id);
                }
            }
        } catch (Exception e) {
            logger.warn("MYSE-16 内部XOQL查询失败: " + xoql, e);
        }
        return ids;
    }

    Long findInvoiceIdByName(String invNumber, RefCache cache) {
        if (cache != null && !cache.disabled) {
            // 批量查过没有就是没有 → 不再二次查询
            return cache.invoiceByName.get(invNumber == null ? null : invNumber.trim());
        }
        // 不带 LIMIT：queryAll 会自动加分页（ORDER BY id LIMIT offset,300）
        List<Long> ids = queryIds("SELECT id FROM proformaInvoice__c WHERE name = '" + escape(invNumber) + "'");
        return ids.isEmpty() ? null : ids.get(0);
    }

    Long vkorgIdByNumber(String vkorg, RefCache cache) {
        if (cache != null && !cache.disabled) {
            return cache.saleorgByName.get(vkorg == null ? null : vkorg.trim());
        }
        List<Long> ids = queryIds("SELECT id FROM saleorg__c WHERE name = '" + escape(vkorg) + "'");
        return ids.isEmpty() ? null : ids.get(0);
    }

    Long resolveByField(String entity, String field, String value, RefCache cache) {
        if (value == null) {
            return null;
        }
        if (cache != null && !cache.disabled) {
            Map<String, Long> map = cache.mapFor(entity, field);
            if (map != null) {
                // 批量查过没有就是没有 → 直接返回，不再二次查询
                return map.get(normalizeKey(entity, field, value));
            }
        }
        try {
            // 不带 LIMIT：queryAll 会自动加分页（ORDER BY id LIMIT offset,300）
            String xoql = "SELECT id FROM " + entity + " WHERE " + field + " = '" + escape(value) + "'";
            List<Long> ids = queryIds(xoql);
            if (!ids.isEmpty()) {
                return ids.get(0);
            }
        } catch (Exception e) {
            logger.warn("MYSE-16 反查失败 entity=" + entity + " " + field + "=" + value, e);
        }
        return null;
    }

    Long resolveOrderPos(String pos, Long orderId, RefCache cache) {
        if (pos == null || orderId == null) {
            return null;
        }
        boolean cached = cache != null && !cache.disabled;
        Set<String> cands = new LinkedHashSet<String>();
        cands.add(pos);
        if (pos.matches("\\d+")) {
            try {
                int v = Integer.parseInt(pos);
                cands.add(String.format("%05d", v)); // 补零5位（如 00010）
                cands.add(String.valueOf(v));        // 裸数字（如 10；沙盒实测 posicion__c 有此格式，Myse15 原样落库不格式化）
            } catch (Exception ignore) {
                // 忽略，保留原值
            }
        }
        if (cached) {
            Map<String, Long> posMap = cache.orderPosByOrder.get(orderId);
            if (posMap == null) {
                return null;   // 该订单下没有明细行（预取已覆盖全批）
            }
            for (String c : cands) {
                Long id = posMap.get(c);
                if (id != null) {
                    return id;
                }
            }
            // 批量查过没有就是没有 → 不再二次查询
            return null;
        }
        // 无预取上下文（不按批处理时的单张调用）→ 实时查一次
        StringBuilder in = new StringBuilder("'").append(escape(pos)).append("'");
        if (pos.matches("\\d+")) {
            try {
                int v = Integer.parseInt(pos);
                in.append(",'").append(String.format("%05d", v)).append("'");
                in.append(",'").append(String.valueOf(v)).append("'");
            } catch (Exception ignore) {
                // 忽略
            }
        }
        String xoql = "SELECT id FROM orderDetail__c WHERE order__c = " + orderId
                + " AND posicion__c IN (" + in + ")";
        List<Long> ids = queryIds(xoql);
        return ids.isEmpty() ? null : ids.get(0);
    }
}
