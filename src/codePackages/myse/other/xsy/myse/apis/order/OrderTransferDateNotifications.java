package other.xsy.myse.apis.order;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.MessageCenter__c;
import other.xsy.myse.utils.JsonValues;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static other.xsy.myse.apis.push.SapDocumentValues.formatDate;
import static other.xsy.myse.apis.push.SapDocumentValues.text;

/** 新建订单的转单日期通知，每张订单汇总一条。 */
final class OrderTransferDateNotifications extends OrderPushSupport {

    private static final int MSG_TYPE_TRANSFER = 3;
    private static final String ORDER_OBJECT = "order__c";

    private final OrderPushRepository repository;

    OrderTransferDateNotifications(OrderPushRepository repository) {
        this.repository = repository;
    }

    void append(List<PendingOrder> insertedOrders, List<PendingDetail> insertedDetails,
                List<PendingDetail> updatedDetails, Map<String, JSONObject> quotes,
                List<MessageCenter__c> notifications) {
        Map<Long, PendingOrder> createdFromQuotes = new LinkedHashMap<>();
        for (PendingOrder order : insertedOrders) {
            Doc doc = order.doc;
            if (doc.orderId != null && doc.sourceQuoteId != null) {
                createdFromQuotes.put(doc.orderId, order);
            }
        }
        if (createdFromQuotes.isEmpty()) {
            return;
        }

        Map<Long, Map<Integer, Long>> orderDates = new LinkedHashMap<>();
        collectWrittenDates(insertedDetails, createdFromQuotes, orderDates);
        collectWrittenDates(updatedDetails, createdFromQuotes, orderDates);

        Set<Long> quoteIds = new LinkedHashSet<>();
        for (Long orderId : orderDates.keySet()) {
            quoteIds.add(createdFromQuotes.get(orderId).doc.sourceQuoteId);
        }
        Map<Long, Map<Integer, Long>> quoteDatesById = repository.querySourceQuoteDates(quoteIds);
        for (Map.Entry<Long, Map<Integer, Long>> order : orderDates.entrySet()) {
            PendingOrder createdOrder = createdFromQuotes.get(order.getKey());
            Doc doc = createdOrder.doc;
            Map<Integer, Long> quoteDates = quoteDatesById.get(doc.sourceQuoteId);
            if (quoteDates == null) {
                continue;
            }
            List<String> changes = describeChanges(order.getValue(), quoteDates);
            if (changes.isEmpty()) {
                continue;
            }
            Long ownerId = createdOrder.order.getOwnerId();
            Long accountId = createdOrder.order.getPurchaseId__c();
            if (accountId == null) {
                JSONObject sourceQuote = quotes.get(text(doc.header, "VGBEL"));
                accountId = JsonValues.readLookupId(sourceQuote, "purchaserId__c");
            }
            if (ownerId == null || accountId == null) {
                logger.warn(TAG + " 转单日期通知缺少接收人或账户 orderNumber=" + doc.orderNumber
                        + ", quoteId=" + doc.sourceQuoteId + ", ownerId=" + ownerId + ", accountId=" + accountId);
                continue;
            }

            String title = "【转单】生成订单" + doc.orderNumber + "期望发货日期变动";
            String content = "因商务政策原因，您转单生成的订单" + doc.orderNumber + "有" + changes.size()
                    + "条订单行期望发货日期发生变动，变动详情如下：\n\n" + String.join("\n", changes);
            notifications.add(MESSAGES.create(title, content, accountId, ownerId,
                    doc.orderNumber, ORDER_OBJECT, MSG_TYPE_TRANSFER));
            logger.info(TAG + " 转单日期通知已生成 orderNumber=" + doc.orderNumber
                    + ", quoteId=" + doc.sourceQuoteId + ", 变更行数=" + changes.size());
        }
    }

    private void collectWrittenDates(List<PendingDetail> details, Map<Long, PendingOrder> createdFromQuotes,
                                     Map<Long, Map<Integer, Long>> dates) {
        for (PendingDetail detail : details) {
            if (detail.written && detail.posKey != null && detail.requestedDate != null
                    && createdFromQuotes.containsKey(detail.orderId)) {
                dates.computeIfAbsent(detail.orderId, ignored -> new TreeMap<>()).put(detail.posKey, detail.requestedDate);
            }
        }
    }

    private List<String> describeChanges(Map<Integer, Long> orderDates, Map<Integer, Long> quoteDates) {
        List<String> changes = new ArrayList<>();
        for (Map.Entry<Integer, Long> row : orderDates.entrySet()) {
            Long quoteDate = quoteDates.get(row.getKey());
            if (quoteDate == null) {
                continue;
            }
            String before = formatDate(quoteDate);
            String after = formatDate(row.getValue());
            if (!before.equals(after)) {
                changes.add("行号" + row.getKey() + "，期望发货日期从" + before + "变为" + after + "；");
            }
        }
        return changes;
    }
}
