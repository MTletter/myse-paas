package other.xsy.myse.apis.delivery;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import other.xsy.myse.utils.SapBatchWrite;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.Delivery__c;
import com.rkhd.platform.sdk.data.model.DeliveryDetail__c;
import com.rkhd.platform.sdk.data.model.OrderDetail__c;
import com.rkhd.platform.sdk.data.model.PackingDetail__c;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.model.BatchOperateResult;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.model.XObject;
import com.rkhd.platform.sdk.service.XObjectService;
import other.xsy.myse.utils.BatchOperateUtils;
import other.xsy.myse.utils.JsonValues;

import other.xsy.myse.apis.delivery.DeliveryNoteData.RefCache;
import other.xsy.myse.apis.delivery.DeliveryNoteData.PreparedDelivery;
import other.xsy.myse.apis.delivery.DeliveryNoteData.DeliveryLine;

/** 发货单批量落库、明细替换、删除留存及订单数量回写。 */
public final class DeliveryNoteWriter {
    private static final Logger logger = LoggerFactory.getLogger();
    private static final int BATCH_SIZE = 200;
    private final DeliveryNoteRepository repository;

    public DeliveryNoteWriter(DeliveryNoteRepository repository) {
        this.repository = repository;
    }

    public void batchUpsertMain(List<PreparedDelivery> prepared) {
        List<PreparedDelivery> inserts = new ArrayList<>();
        List<PreparedDelivery> updates = new ArrayList<>();
        for (PreparedDelivery p : prepared) {
            if (p.failed || p.isDelete || p.delivery == null) {
                continue;
            }
            (p.isNew ? inserts : updates).add(p);
        }
        upsertBatch(updates, false);
        upsertBatch(inserts, true);
        logger.info("MYSE-17 主记录批量落库完成: 新增=" + inserts.size() + ", 更新=" + updates.size());
    }

    private void upsertBatch(List<PreparedDelivery> targets, boolean insert) {
        for (int i = 0; i < targets.size(); i += BATCH_SIZE) {
            List<PreparedDelivery> part = targets.subList(i, Math.min(i + BATCH_SIZE, targets.size()));
            List<Delivery__c> objs = new ArrayList<>();
            for (PreparedDelivery p : part) {
                objs.add(p.delivery);
            }
            try {
                BatchOperateResult br = insert
                        ? SapBatchWrite.insert(objs, true, true)
                        : SapBatchWrite.update(objs, true, true);
                List<OperateResult> ops = br == null ? null : br.getOperateResults();
                for (int k = 0; k < part.size(); k++) {
                    OperateResult op = (ops != null && k < ops.size()) ? ops.get(k) : null;
                    if (op != null && Boolean.TRUE.equals(op.getSuccess()) && (!insert || op.getDataId() != null)) {
                        if (insert) part.get(k).delivery.setId(op.getDataId());
                        part.get(k).deliveryId = insert ? op.getDataId() : part.get(k).delivery.getId();
                        part.get(k).result.put("deliveryId", String.valueOf(part.get(k).deliveryId));
                    } else {
                        String err = op == null ? "无返回" : op.getErrorMessage();
                        part.get(k).result.put("action", "error");
                        part.get(k).result.put("error", (insert ? "保存" : "更新") + "发货单失败: " + err);
                        logger.error("MYSE-17 批量" + (insert ? "插入" : "更新") + "发货单失败 dnNumber="
                                + part.get(k).dnNumber + " err=" + err);
                    }
                }
            } catch (Exception e) {
                logger.error("MYSE-17 批量" + (insert ? "插入" : "更新") + "发货单异常", e);
                for (PreparedDelivery p : part) {
                    p.result.put("action", "error");
                    p.result.put("error", "批量" + (insert ? "插入" : "更新") + "异常: " + e.getMessage());
                }
            }
        }
    }

    public void batchSyncDetails(List<PreparedDelivery> prepared, RefCache cache, List<String> errors) {
        // ===== 1) 批量删除旧明细 =====
        List<XObject> toDelete = new ArrayList<>();
        int before = 0;
        for (PreparedDelivery p : prepared) {
            if (p.failed || p.isDelete || p.deliveryId == null) {
                continue;
            }
            collectChildStubs(p, cache, p.isNew, toDelete);
            // 本单删除的明细数（不是累计值）
            p.deletedItemCount = toDelete.size() - before;
            before = toDelete.size();
        }
        int deleted = BatchOperateUtils.batchDelete(toDelete, "发货单明细", errors);

        // ===== 2) 批量插入新明细 =====
        // 2-a) 先插发货单明细，并回填 id（装箱单 lineNumber__c 依赖发货单明细 id）
        List<DeliveryLine> allLines = new ArrayList<>();
        for (PreparedDelivery p : prepared) {
            if (p.failed || p.isDelete || p.deliveryId == null) {
                continue;
            }
            for (DeliveryLine line : p.lines) {
                line.record.setDelivery__c(p.deliveryId);
                allLines.add(line);
                if (line.record.getOrderLineNumber__c() != null) {
                    p.affectedOrderDetailIds.add(line.record.getOrderLineNumber__c());
                }
            }
            p.insertedLineCount = p.lines.size();
        }
        Map<Long, Map<String, Long>> insertedLineIds = new HashMap<>();
        int insertedLines = insertDeliveryDetails(allLines, "发货单明细", errors, insertedLineIds);

        // 2-b) 按发货单 ID 和 SAP POSNR 关联本次插入成功的明细。
        backfillPackLineRefs(prepared, insertedLineIds);

        // 2-c) 再插装箱单明细
        List<XObject> packInsert = new ArrayList<>();
        for (PreparedDelivery p : prepared) {
            if (p.failed || p.isDelete || p.deliveryId == null) {
                continue;
            }
            for (PackingDetail__c pk : p.packs) {
                pk.setDelivery__c(p.deliveryId);
                packInsert.add(pk);
            }
            p.insertedPackCount = p.packs.size();
        }
        int insertedPacks = BatchOperateUtils.batchInsertSapRecords(packInsert, "装箱单明细", errors);

        // 回填出参
        for (PreparedDelivery p : prepared) {
            if (p.failed || p.isDelete || p.deliveryId == null) {
                continue;
            }
            p.result.put("deliveryId", String.valueOf(p.deliveryId));
            p.result.put("deliveryLineCount", p.insertedLineCount);
            p.result.put("packingLineCount", p.insertedPackCount);
            p.result.put("deletedItemCount", p.deletedItemCount);
            cache.affectedOrderDetailIds.addAll(p.affectedOrderDetailIds);
        }
        logger.info("MYSE-17 明细批量落库完成: 插入发货明细=" + insertedLines
                + ", 插入装箱明细=" + insertedPacks + ", 删除=" + deleted);
    }

    private int insertDeliveryDetails(List<DeliveryLine> lines, String label, List<String> errors,
                                      Map<Long, Map<String, Long>> insertedLineIds) {
        if (lines == null || lines.isEmpty()) {
            return 0;
        }
        int success = 0;
        for (int i = 0; i < lines.size(); i += BATCH_SIZE) {
            List<DeliveryLine> part = lines.subList(i, Math.min(i + BATCH_SIZE, lines.size()));
            List<DeliveryDetail__c> records = new ArrayList<>(part.size());
            for (DeliveryLine line : part) {
                records.add(line.record);
            }
            try {
                BatchOperateResult br = SapBatchWrite.insert(records, true, true);
                if (br == null || !Boolean.TRUE.equals(br.getSuccess())) {
                    BatchOperateUtils.addError(errors, "批量插入" + label + "整批失败: "
                            + (br == null ? "无返回" : br.getErrorMessage()));
                    continue;
                }
                List<OperateResult> ops = br.getOperateResults();
                // 返回条数不一致时无法安全地按位置对应输入行，本批不建立装箱关联。
                boolean resultsAligned = ops != null && ops.size() == part.size();
                if (ops != null && !resultsAligned) {
                    logger.warn("MYSE-17 发货明细插入返回条数不匹配，跳过本批装箱关联"
                            + " batch=" + (i / BATCH_SIZE + 1) + ", submitted=" + part.size()
                            + ", returned=" + ops.size());
                }
                for (int k = 0; k < part.size(); k++) {
                    OperateResult op = (ops != null && k < ops.size()) ? ops.get(k) : null;
                    if (op != null && Boolean.TRUE.equals(op.getSuccess()) && op.getDataId() != null) {
                        success++;
                        if (resultsAligned) {
                            DeliveryLine line = part.get(k);
                            if (line.position != null) {
                                insertedLineIds.computeIfAbsent(line.record.getDelivery__c(), id -> new HashMap<>())
                                        .putIfAbsent(normalizePosition(line.position), op.getDataId());
                            }
                        }
                    } else {
                        BatchOperateUtils.addError(errors, "批量插入" + label + "失败: "
                                + (op == null ? "无返回" : op.getErrorMessage()));
                    }
                }
            } catch (Exception e) {
                BatchOperateUtils.addError(errors, "批量插入" + label + "异常: " + e.getMessage());
                logger.error("批量插入" + label + "异常", e);
            }
        }
        return success;
    }

    private void backfillPackLineRefs(List<PreparedDelivery> prepared, Map<Long, Map<String, Long>> insertedLineIds) {
        for (PreparedDelivery p : prepared) {
            if (p.failed || p.isDelete || p.deliveryId == null || p.packPositions.isEmpty()) {
                continue;
            }
            Map<String, Long> deliveryLines = insertedLineIds.get(p.deliveryId);
            for (Map.Entry<PackingDetail__c, String> en : p.packPositions.entrySet()) {
                String position = en.getValue();
                Long ddId = deliveryLines == null ? null : deliveryLines.get(normalizePosition(position));
                if (ddId != null) {
                    en.getKey().setLineNumber__c(ddId);
                } else {
                    logger.warn("MYSE-17 装箱单 POSNR 未匹配本次插入的发货明细 dnNumber=" + p.dnNumber
                            + ", deliveryId=" + p.deliveryId + ", boxNumber=" + en.getKey().getName()
                            + ", POSNR=" + position);
                }
            }
        }
    }

    private static String normalizePosition(String position) {
        // SAP 行项目号可能是 10、0010 或 000010，保留非数字值的原样匹配。
        return position.matches("[0-9]+") ? position.replaceFirst("^0+(?=[0-9])", "") : position;
    }

    public void deleteDeliveries(List<PreparedDelivery> prepared, RefCache cache, List<String> errors) {
        List<PreparedDelivery> deletes = new ArrayList<>();
        for (PreparedDelivery p : prepared) {
            if (p.isDelete && !p.failed) {
                deletes.add(p);
            }
        }
        if (deletes.isEmpty()) {
            return;
        }
        // 1) 批量删子明细
        List<XObject> detailStubs = new ArrayList<>();
        int before = 0;
        for (PreparedDelivery p : deletes) {
            if (p.deliveryId == null) {
                p.deletedItemCount = 0;
                continue;
            }
            p.affectedOrderDetailIds.addAll(repository.queryLinkedOrderDetailIds(p.deliveryId, cache));
            collectChildStubs(p, cache, false, detailStubs);
            // 本单删除的明细数（不是累计值）
            p.deletedItemCount = detailStubs.size() - before;
            before = detailStubs.size();
        }
        BatchOperateUtils.batchDelete(detailStubs, "发货单明细", errors);

        // 2) 删除留存快照（批量写 deliveryDeleteLog__c）
        batchArchiveBeforeDelete(deletes, cache, errors);

        // 3) 批量删主记录
        List<XObject> mainStubs = new ArrayList<>();
        for (PreparedDelivery p : deletes) {
            if (p.deliveryId == null) {
                continue;
            }
            Delivery__c stub = new Delivery__c();
            stub.setId(p.deliveryId);
            mainStubs.add(stub);
        }
        BatchOperateUtils.batchDelete(mainStubs, "发货单", errors);

        for (PreparedDelivery p : deletes) {
            p.result.put("action", "delete");
            p.result.put("deletedItemCount", p.deletedItemCount);
            cache.affectedOrderDetailIds.addAll(p.affectedOrderDetailIds);
            if (p.deliveryId == null) {
                logger.info("MYSE-17 删除：未找到发货单 dnNumber=" + p.dnNumber);
            } else {
                logger.info("MYSE-17 删除发货单成功 dnNumber=" + p.dnNumber + ", 子明细=" + p.deletedItemCount);
            }
        }
    }

    private void batchArchiveBeforeDelete(List<PreparedDelivery> deletes, RefCache cache, List<String> errors) {
        if (DeliveryNoteBusinessTypes.DELETE_LOG == null) {
            logger.warn("MYSE-17 未配置 deliveryDeleteLog__c 业务类型，跳过删除留存（不影响删除）");
            return;
        }
        List<XObject> logs = new ArrayList<>();
        for (PreparedDelivery p : deletes) {
            if (p.deliveryId == null) {
                continue;
            }
            try {
                // 1) 发货单主记录全字段快照（批量预取优先，避免每单 3 次查询）
                String deliveryJson = null;
                String detailJson = null;
                String packingJson = null;
                if (cache != null && !cache.disabled) {
                    deliveryJson = cache.deliverySnapshotJson.get(p.deliveryId);
                    detailJson = cache.detailSnapshotJson.get(p.deliveryId);
                    packingJson = cache.packingSnapshotJson.get(p.deliveryId);
                }
                if (deliveryJson == null) {
                    deliveryJson = repository.queryRowsToJson("SELECT * FROM delivery__c WHERE id = " + p.deliveryId);
                }
                if (detailJson == null) {
                    detailJson = repository.queryRowsToJson("SELECT * FROM deliveryDetail__c WHERE delivery__c = " + p.deliveryId);
                }
                if (packingJson == null) {
                    packingJson = repository.queryRowsToJson("SELECT * FROM packingDetail__c WHERE delivery__c = " + p.deliveryId);
                }
                int detailCount = countJsonRows(detailJson) + countJsonRows(packingJson);

                // 2) 组装留存记录
                // model.jar 尚无 deliveryDeleteLog__c 实体类，且 SDK 的 XObject 没有公开构造器，
                // 故反射 new + setAttribute 逐字段写入，字段名带 __c 后缀。
                XObject logObj = newXObjectInstance();
                if (logObj == null) {
                    logger.warn("MYSE-17 无法实例化 XObject，跳过删除留存 dnNumber=" + p.dnNumber);
                    continue;
                }
                Map<String, Object> attrs = new LinkedHashMap<>();
                attrs.put("entityType", DeliveryNoteBusinessTypes.DELETE_LOG);
                attrs.put("name", p.dnNumber + "-删除-" + System.currentTimeMillis());
                attrs.put("dnNumber__c", p.dnNumber);
                attrs.put("deliveryId__c", String.valueOf(p.deliveryId));
                attrs.put("actionCode__c", "D");
                attrs.put("deleteTime__c", System.currentTimeMillis());
                attrs.put("detailCount__c", detailCount);
                attrs.put("deliveryJson__c", deliveryJson);
                attrs.put("detailJson__c", detailJson);
                attrs.put("packingJson__c", packingJson);
                JSONArray affected = new JSONArray();
                for (Long id : p.affectedOrderDetailIds) {
                    affected.add(id);
                }
                JSONObject affectedWrap = new JSONObject();
                affectedWrap.put("orderDetailIds", affected);
                attrs.put("rawRequestJson__c", affectedWrap.toJSONString());
                for (Map.Entry<String, Object> en : attrs.entrySet()) {
                    logObj.setAttribute(en.getKey(), en.getValue());
                }
                logs.add(logObj);
            } catch (Exception e) {
                // 留存失败不阻断删除
                logger.error("MYSE-17 删除留存组装异常（不影响删除主流程） dnNumber=" + p.dnNumber, e);
            }
        }
        int written = BatchOperateUtils.batchInsert(logs, "删除留存日志", errors);
        logger.info("MYSE-17 删除留存批量写入完成: 写入=" + written + "/" + logs.size());
    }

    public void refreshOrderShippedQuantity(Set<Long> orderDetailIds) {
        if (orderDetailIds == null || orderDetailIds.isEmpty()) {
            return;
        }
        List<Long> ids = new ArrayList<>();
        for (Long id : orderDetailIds) {
            if (id != null) {
                ids.add(id);
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        try {
            // ===== 一次查全部受影响订单明细的发货数量，按 orderLineNumber__c 分组汇总 =====
            // （原来每个订单明细单独查一次 → 批次大时查询数爆炸）
            Map<Long, Long> shippedMap = new HashMap<>();
            for (int i = 0; i < ids.size(); i += BATCH_SIZE) {
                List<Long> part = ids.subList(i, Math.min(i + BATCH_SIZE, ids.size()));
                String inIds = repository.joinIds(part);
                String sql = "SELECT orderLineNumber__c, quantityShipped__c FROM deliveryDetail__c"
                        + " WHERE orderLineNumber__c IN (" + inIds + ")";
                for (JSONObject rec : repository.queryAll(sql)) {
                    if (rec == null) {
                        continue;
                    }
                    Long odId = JsonValues.readLookupId(rec, "orderLineNumber__c");
                    if (odId == null) {
                        continue;
                    }
                    long qty = 0L;
                    Object v = rec.get("quantityShipped__c");
                    if (v instanceof Number) {
                        qty = ((Number) v).longValue();
                    } else if (v != null) {
                        Double d = JsonValues.parseDouble(v);
                        if (d != null) {
                            qty = d.longValue();
                        }
                    }
                    Long cur = shippedMap.get(odId);
                    shippedMap.put(odId, (cur == null ? 0L : cur) + qty);
                }
            }

            // ===== 批量回写 =====
            List<OrderDetail__c> toUpdate = new ArrayList<>();
            for (Long odId : ids) {
                OrderDetail__c od = new OrderDetail__c();
                od.setId(odId);
                Long total = shippedMap.get(odId);
                od.setShippedQuantity__c(total == null ? Long.valueOf(0L) : total);
                toUpdate.add(od);
            }
            BatchOperateResult r = XObjectService.instance().update(toUpdate, true, true);
            boolean ok = r != null && Boolean.TRUE.equals(r.getSuccess());
            logger.info("MYSE-17 订单明细已发货数量汇总完成: 影响=" + ids.size()
                    + ", 批量回写=" + (ok ? "成功" : "失败 err=" + (r == null ? "null" : r.getErrorMessage())));
        } catch (Exception e) {
            logger.error("MYSE-17 汇总订单明细发货数量异常 影响=" + ids.size(), e);
        }
    }

    private XObject newXObjectInstance() {
        // 路线1：平台实体类（model.jar 刷新后会生成 DeliveryDeleteLog__c）
        try {
            Class<?> entityClass = Class.forName("com.rkhd.platform.sdk.data.model.DeliveryDeleteLog__c");
            Object entity = entityClass.getDeclaredConstructor().newInstance();
            return (XObject) entity;
        } catch (ClassNotFoundException e) {
            logger.info("MYSE-17 model.jar 暂无 DeliveryDeleteLog__c 实体类，退化用 XObject 反射写入");
        } catch (Exception e) {
            logger.warn("MYSE-17 实例化 DeliveryDeleteLog__c 失败，退化用 XObject: " + e.getMessage());
        }
        // 路线2：反射创建 XObject（SDK 未暴露公开无参构造器）
        try {
            java.lang.reflect.Constructor<?> c;
            try {
                c = XObject.class.getDeclaredConstructor();
            } catch (NoSuchMethodException e) {
                c = null;
                for (java.lang.reflect.Constructor<?> cand : XObject.class.getDeclaredConstructors()) {
                    if (cand.getParameterTypes().length == 0) {
                        c = cand;
                        break;
                    }
                }
                if (c == null) {
                    logger.warn("MYSE-17 XObject 无可用无参构造器，无法创建留存记录");
                    return null;
                }
            }
            c.setAccessible(true);
            return (XObject) c.newInstance();
        } catch (Exception e) {
            logger.warn("MYSE-17 反射创建 XObject 失败: " + e.getMessage());
            return null;
        }
    }

    private int countJsonRows(String json) {
        try {
            if (json == null || json.trim().isEmpty()) {
                return 0;
            }
            JSONArray arr = JSON.parseArray(json);
            return arr == null ? 0 : arr.size();
        } catch (Exception e) {
            return 0;
        }
    }
    /** 保留先发货明细、后装箱明细的收集顺序。 */
    private void collectChildStubs(PreparedDelivery delivery, RefCache cache, boolean isNew, List<XObject> target) {
        for (Long id : repository.childIdsOf(delivery.deliveryId, "deliveryDetail__c", cache, isNew)) {
            DeliveryDetail__c stub = new DeliveryDetail__c();
            stub.setId(id);
            target.add(stub);
        }
        for (Long id : repository.childIdsOf(delivery.deliveryId, "packingDetail__c", cache, isNew)) {
            PackingDetail__c stub = new PackingDetail__c();
            stub.setId(id);
            target.add(stub);
        }
    }
}
