package other.xsy.myse.apis.order;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.MessageCenter__c;
import other.xsy.myse.utils.JsonValues;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 已保存的订单行变更按有效订阅人生成站内信。 */
final class OrderSubscriptionNotifications extends OrderPushSupport {
    private final OrderPushRepository repository;

    OrderSubscriptionNotifications(OrderPushRepository repository) {
        this.repository = repository;
    }

    void append(List<PendingDetail> updates, List<MessageCenter__c> notifications) {
        Map<Long, PendingDetail> changed = new LinkedHashMap<>();
        for (PendingDetail pending : updates) {
            if (pending.written && pending.doc.orderWritten && pending.detail.getId() != null) {
                changed.put(pending.detail.getId(), pending);
            }
        }
        changed.values().removeIf(pending -> pending.doc.accountId == null
                || (pending.subscribedStatusChange == null && pending.subscribedPromiseDateChange == null));
        if (changed.isEmpty()) {
            return;
        }
        Map<Long, List<JSONObject>> subscriptions = repository.queryActiveSubscriptions(changed.keySet());
        int previousCount = notifications.size();
        for (Map.Entry<Long, PendingDetail> entry : changed.entrySet()) {
            List<JSONObject> rows = subscriptions.get(entry.getKey());
            if (rows == null) {
                continue;
            }
            PendingDetail pending = entry.getValue();
            Doc doc = pending.doc;
            for (Long subscriberId : subscribers(rows, doc)) {
                if (pending.subscribedStatusChange != null) {
                    notifications.add(MESSAGES.create("【订阅通知】订单行状态发生变更",
                            pending.subscribedStatusChange, doc.accountId, subscriberId, doc.orderNumber,
                            "order__c", MSG_TYPE_SUBSCRIBE));
                }
                if (pending.subscribedPromiseDateChange != null) {
                    notifications.add(MESSAGES.create("【订阅通知】预计交货日期发生变更",
                            pending.subscribedPromiseDateChange, doc.accountId, subscriberId, doc.orderNumber,
                            "order__c", MSG_TYPE_SUBSCRIBE));
                }
            }
        }
        logger.info(TAG + " 订单行订阅通知: 变更明细数=" + changed.size() + ", 有订阅明细数="
                + subscriptions.size() + ", 通知数=" + (notifications.size() - previousCount));
    }

    private Set<Long> subscribers(List<JSONObject> subscriptions, Doc doc) {
        Set<Long> subscribers = new LinkedHashSet<>();
        for (JSONObject row : subscriptions) {
            Long subscriberId = JsonValues.asLong(row.get("subscriber__c"));
            Long orderId = JsonValues.asLong(row.get("order__c"));
            Long accountId = JsonValues.asLong(row.get("account__c"));
            if (subscriberId != null && subscriberId > 0
                    && (orderId == null || doc.orderId.equals(orderId))
                    && (accountId == null || doc.accountId.equals(accountId))) {
                subscribers.add(subscriberId);
            }
        }
        return subscribers;
    }
}
