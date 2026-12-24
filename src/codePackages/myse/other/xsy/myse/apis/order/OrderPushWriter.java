package other.xsy.myse.apis.order;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.MessageCenter__c;
import com.rkhd.platform.sdk.data.model.Order__c;
import com.rkhd.platform.sdk.data.model.OrderDetail__c;
import com.rkhd.platform.sdk.data.model.Quote__c;
import com.rkhd.platform.sdk.exception.ApiEntityServiceException;
import com.rkhd.platform.sdk.model.BatchOperateResult;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.service.XObjectService;
import other.xsy.myse.utils.JsonValues;
import other.xsy.myse.utils.SapBatchWrite;
import java.util.*;

import other.xsy.myse.apis.*;

/** 批量写入和回写；保持原接口处理顺序与异常规则。 */
final class OrderPushWriter extends OrderPushSupport {
    private static final int MSG_STATUS_CHANGED = 6;

    private final OrderPushService context;

    OrderPushWriter(OrderPushService context) {
        this.context = context;
    }

    int writeBackSourceQuotes(List<Doc> docs, Collection<JSONObject> sourceQuotes,
                              List<MessageCenter__c> notifications) {
        int fail = 0;
        // quoteId → Quote__c（同 id 后覆盖前）
        Map<Long, Quote__c> byQuoteId = new LinkedHashMap<>();
        for (Doc doc : docs) {
            if (doc.sourceQuoteId == null) {
                continue;
            }
            if (doc.orderId == null) {
                // 订单没落库/没拿到 id → 无法建立关联，跳过并告警
                fail++;
                logger.warn(TAG + " 订单未落库，跳过源报价单回写（relevantOrder__c 无法赋值）"
                        + " orderNumber=" + doc.orderNumber + ", quoteId=" + doc.sourceQuoteId);
                continue;
            }
            Quote__c upQuote = new Quote__c();
            upQuote.setId(doc.sourceQuoteId);
            if (doc.sourceQuoteVerifier == null) {
                // 报价单还没有验证人 → 用本次报文的 USERNAME 填充（原有行为）
                upQuote.setVerifier__c(doc.verifierName);
            } else {
                // 报价单已有验证人 → 保持不动（不 set 该字段即为部分更新，库里原值保留）
                logger.info(TAG + " 源报价单已有验证人，不覆盖: quoteId=" + doc.sourceQuoteId
                        + ", orderNumber=" + doc.orderNumber + ", verifier=" + doc.sourceQuoteVerifier);
            }
            upQuote.setQuoteStatus__c(4);
            upQuote.setRelevantOrder__c(doc.orderId);
            byQuoteId.put(doc.sourceQuoteId, upQuote);
        }
        if (byQuoteId.isEmpty()) {
            return fail;
        }
        List<Quote__c> updates = new ArrayList<>(byQuoteId.values());
        BatchOperateResult br;
        try {
            br = XObjectService.instance().update(updates, true, true);
        } catch (Exception e) {
            logger.error(TAG + " 源报价单回写失败 条数=" + updates.size() + " err=" + e.getMessage(), e);
            return fail + updates.size();
        }
        boolean ok = br != null && Boolean.TRUE.equals(br.getSuccess());
        logger.info(TAG + " 源报价单回写: 条数=" + updates.size() + " success=" + ok
                + " err=" + (br == null ? "null" : br.getErrorMessage()));
        if (!ok) {
            return fail + updates.size();
        }
        List<OperateResult> results = br.getOperateResults();
        if (results == null || results.size() != updates.size()) {
            logger.warn(TAG + " 源报价单回写结果未逐条对应，跳过全部确认通知 条数=" + updates.size());
            return fail;
        }
        Set<Long> writtenQuoteIds = new HashSet<>();
        for (int i = 0; i < updates.size(); i++) {
            Long quoteId = updates.get(i).getId();
            OperateResult result = results.get(i);
            if (result != null && Boolean.TRUE.equals(result.getSuccess())
                    && (result.getDataId() == null || quoteId.equals(result.getDataId()))) {
                writtenQuoteIds.add(quoteId);
            } else {
                fail++;
                logger.warn(TAG + " 源报价单单条回写未确认 quoteId=" + quoteId
                        + " resultId=" + (result == null ? null : result.getDataId())
                        + " err=" + (result == null ? "缺少结果" : result.getErrorMessage()));
            }
        }
        appendQuoteConfirmationNotices(sourceQuotes, writtenQuoteIds, notifications);
        return fail;
    }

    private void appendQuoteConfirmationNotices(Collection<JSONObject> sourceQuotes, Set<Long> writtenQuoteIds,
                                              List<MessageCenter__c> notifications) {
        for (JSONObject quote : sourceQuotes) {
            Long quoteId = JsonValues.asLong(quote.get("id"));
            if (!writtenQuoteIds.remove(quoteId)) {
                continue;
            }
            Long previousStatus = JsonValues.asLongValue(quote.get("quoteStatus__c"));
            if (previousStatus == null || previousStatus == 4) {
                continue;
            }
            Long ownerId = JsonValues.asLong(quote.get("ownerId"));
            Long accountId = JsonValues.asLong(quote.get("purchaserId__c"));
            String quoteNumber = trimToNull(quote.getString("quoteNumberAutoGenerate__c"));
            if (ownerId == null || ownerId <= 0 || accountId == null || accountId <= 0 || quoteNumber == null) {
                logger.warn(TAG + " 源报价单缺少单号、账户或负责人，跳过全部确认通知 quoteId=" + quoteId
                        + " accountId=" + accountId + " ownerId=" + ownerId);
                continue;
            }
            notifications.add(newNotification("【通知】报价单已全部确认",
                    "报价单 " + quoteNumber + " 已全部确认。", accountId, ownerId, quoteNumber, "quote__c",
                    MSG_STATUS_CHANGED));
        }
    }

    void writeBackSpecialOrders(List<Doc> docs) {
        for (Doc doc : docs) {
            writeBackSpecialOrder(doc.pmsFlag, doc.pmsId, doc.orderId, doc.orderNumber, false);
        }
    }

    int writeOrders(List<PendingOrder> pendings, boolean isInsert) {
        int fail = 0;
        if (pendings.isEmpty()) {
            return fail;
        }
        String opName = isInsert ? "insert" : "update";
        for (int from = 0; from < pendings.size(); from += WRITE_BATCH_SIZE) {
            List<PendingOrder> part = pendings.subList(from, Math.min(from + WRITE_BATCH_SIZE, pendings.size()));
            List<Order__c> objs = new ArrayList<>();
            for (PendingOrder p : part) {
                objs.add(p.o);
            }
            BatchOperateResult br;
            try {
                br = isInsert
                        ? SapBatchWrite.insert(objs, true, true)
                        : SapBatchWrite.update(objs, true, true);
            } catch (Exception e) {
                logger.error(TAG + " 批量" + opName + "订单异常 条数=" + part.size() + " err=" + e.getMessage(), e);
                fail += part.size();
                continue;
            }
            boolean batchOk = br != null && Boolean.TRUE.equals(br.getSuccess());
            List<OperateResult> ops = br == null ? null : br.getOperateResults();
            int partFail = 0;
            for (int k = 0; k < part.size(); k++) {
                PendingOrder p = part.get(k);
                OperateResult r = (ops != null && k < ops.size()) ? ops.get(k) : null;
                if (batchOk && r != null && Boolean.TRUE.equals(r.getSuccess())) {
                    Long id = isInsert ? r.getDataId() : p.o.getId();
                    if (id != null) {
                        p.o.setId(id);
                        p.doc.orderId = id;
                        p.doc.orderWritten = ops.size() == part.size();
                    } else {
                        partFail++;
                        logger.error(TAG + " 订单" + opName + "后未获取到 id orderNumber=" + p.doc.orderNumber);
                    }
                } else {
                    partFail++;
                    String err = !batchOk
                            ? (br == null ? "批量" + opName + "返回 null" : br.getErrorMessage())
                            : (r == null ? "单条结果缺失" : r.getErrorMessage());
                    logger.error(TAG + " 订单" + opName + "失败 orderNumber=" + p.doc.orderNumber + " err=" + err);
                }
            }
            fail += partFail;
            logger.info(TAG + " 批量" + opName + "订单 成功=" + (part.size() - partFail) + "/" + part.size());
        }
        return fail;
    }

    int writeDetails(List<PendingDetail> pendings, boolean isInsert,
                             Map<Long, Map<Integer, ExistingDetail>> existingByOrder) {
        int fail = 0;
        if (pendings.isEmpty()) {
            return fail;
        }
        String opName = isInsert ? "insert" : "update";
        for (int from = 0; from < pendings.size(); from += WRITE_BATCH_SIZE) {
            List<PendingDetail> part = pendings.subList(from, Math.min(from + WRITE_BATCH_SIZE, pendings.size()));
            List<OrderDetail__c> objs = new ArrayList<>();
            for (PendingDetail p : part) {
                objs.add(p.d);
            }
            BatchOperateResult br;
            try {
                br = isInsert
                        ? SapBatchWrite.insert(objs, true, false)
                        : SapBatchWrite.update(objs, false, false);
            } catch (Exception e) {
                logger.error(TAG + " 批量" + opName + "明细异常 条数=" + part.size() + " err=" + e.getMessage(), e);
                fail += part.size();
                continue;
            }
            boolean batchOk = br != null && Boolean.TRUE.equals(br.getSuccess());
            List<OperateResult> ops = br == null ? null : br.getOperateResults();
            boolean resultsAligned = ops != null && ops.size() == part.size();
            int ok = 0;
            for (int k = 0; k < part.size(); k++) {
                PendingDetail p = part.get(k);
                OperateResult r = (ops != null && k < ops.size()) ? ops.get(k) : null;
                if (batchOk && r != null && Boolean.TRUE.equals(r.getSuccess())) {
                    // 通知需要确认 SDK 返回结果与明细一一对应。
                    p.written = resultsAligned;
                    ok++;
                    if (isInsert && r.getDataId() != null && p.posKey != null) {
                        Map<Integer, ExistingDetail> byPos = existingByOrder.get(p.orderId);
                        if (byPos == null) {
                            byPos = new HashMap<>();
                            existingByOrder.put(p.orderId, byPos);
                        }
                        ExistingDetail ref = new ExistingDetail();
                        ref.id = r.getDataId();
                        ref.requestedDeliveryDate = p.rdd;
                        ref.promiseDate = p.pd;
                        byPos.put(p.posKey, ref);
                    }
                } else {
                    String err = !batchOk
                            ? (br == null ? "批量" + opName + "返回 null" : br.getErrorMessage())
                            : (r == null ? "单条结果缺失" : r.getErrorMessage());
                    logger.error(TAG + " 明细" + opName + "失败 orderNumber="
                            + (p.doc == null ? null : p.doc.orderNumber) + " 行号=" + p.posKey + " err=" + err);
                }
            }
            fail += part.size() - ok;
            logger.info(TAG + " 批量" + opName + "明细 成功=" + ok + "/" + part.size());
        }
        return fail;
    }

    int deleteOrder(String orderNumber) throws ApiEntityServiceException {
        List<Long> ids = context.repository.queryIds("SELECT id FROM order__c WHERE orderNumberAutoGenerate__c = '"
                + escape(orderNumber) + "' LIMIT 1");
        if (ids.isEmpty()) {
            logger.info(TAG + " 删除：未找到订单 orderNumber=" + orderNumber);
            return 0;
        }
        Long orderId = ids.get(0);
//        int deletedDetails = deleteOrderDetails(orderId);
        Order__c stub = new Order__c();
        stub.setId(orderId);
        OperateResult res=XObjectService.instance().delete(stub,true);
        logger.info(TAG + " 删除订单状态 orderNumber=" + orderNumber + ", 明细=" + res.getErrorMessage());
        return 0;
    }
}
