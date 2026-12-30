package other.xsy.myse.apis.order;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.MessageCenter__c;
import com.rkhd.platform.sdk.data.model.Order__c;
import com.rkhd.platform.sdk.data.model.Quote__c;
import com.rkhd.platform.sdk.exception.ApiEntityServiceException;
import com.rkhd.platform.sdk.model.BatchOperateResult;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.service.XObjectService;
import other.xsy.myse.apis.push.PushBatchWriter;
import other.xsy.myse.apis.push.PushNotifications;
import other.xsy.myse.apis.push.SpecialOrderLink;
import other.xsy.myse.utils.JsonValues;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static other.xsy.myse.apis.push.SapDocumentValues.trimToNull;

final class OrderPushWriter extends OrderPushSupport {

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
            notifications.add(MESSAGES.create("【通知】报价单已全部确认",
                    "报价单 " + quoteNumber + " 已全部确认。", accountId, ownerId, quoteNumber, "quote__c",
                    PushNotifications.STATUS_CHANGED));
        }
    }

    void writeBackSpecialOrders(List<Doc> docs) {
        for (Doc doc : docs) {
            SpecialOrderLink.ORDER.write(doc.pmsFlag, doc.pmsId, doc.orderId, doc.orderNumber);
        }
    }

    int writeOrders(List<PendingOrder> orders, boolean insert) {
        return PushBatchWriter.ORDERS.write(orders, insert, p -> p.order,
                p -> "orderNumber=" + p.doc.orderNumber,
                (p, id, aligned) -> {
                    p.doc.orderId = id;
                    p.doc.orderWritten = aligned;
                });
    }

    int writeDetails(List<PendingDetail> details, boolean insert) {
        return PushBatchWriter.ORDER_LINES.write(details, insert, p -> p.detail,
                p -> "orderNumber=" + (p.doc == null ? null : p.doc.orderNumber) + " 行号=" + p.posKey,
                (p, id, aligned) -> p.written = aligned);
    }

    void deleteOrder(String orderNumber, Long orderId) throws ApiEntityServiceException {
        if (orderId == null) {
            logger.info(TAG + " 删除：未找到订单 orderNumber=" + orderNumber);
            return;
        }
        Order__c stub = new Order__c();
        stub.setId(orderId);
        OperateResult res = XObjectService.instance().delete(stub, true);
        if (res == null || !Boolean.TRUE.equals(res.getSuccess())) {
            logger.error(TAG + " 删除订单失败 orderNumber=" + orderNumber + ", orderId=" + orderId
                    + ", err=" + (res == null ? "无返回" : res.getErrorMessage()));
            return;
        }
        logger.info(TAG + " 删除订单成功: orderNumber=" + orderNumber + ", orderId=" + orderId);
    }
}
