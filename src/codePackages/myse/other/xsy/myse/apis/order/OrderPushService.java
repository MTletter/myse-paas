package other.xsy.myse.apis.order;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.MessageCenter__c;
import com.rkhd.platform.sdk.exception.ScriptBusinessException;
import other.xsy.myse.apis.push.PendingChanges;
import other.xsy.myse.apis.push.SapDocumentParser;
import other.xsy.myse.utils.HttpUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class OrderPushService extends OrderPushSupport {
    private final OrderPushRepository repository = new OrderPushRepository();
    private final OrderPushMapper mapper = new OrderPushMapper();
    private final OrderPushWriter writer = new OrderPushWriter();
    private final OrderTransferDateNotifications transferNotifications = new OrderTransferDateNotifications(repository);
    private final OrderSubscriptionNotifications subscriptionNotifications = new OrderSubscriptionNotifications(repository);

    public String execute(String body) {
        try {
            if (body == null || body.isEmpty()) {
                logger.warn(TAG + " 请求体为空，忽略");
            } else {
                JSONObject root = JSON.parseObject(body);
                List<Doc> docs = SapDocumentParser.ORDER.parse(root, Doc::new);
                if (docs.isEmpty()) {
                    logger.warn(TAG + " 无有效订单，忽略");
                }
                List<Doc> upserts = handleDeletes(docs);
                if (!upserts.isEmpty()) {
                    syncDocuments(root, upserts);
                }
            }
        } catch (Exception e) {
            logger.error(TAG + " 推送销售订单处理异常", e);
        }
        return HttpUtil.success(null).toJSONString();
    }

    private List<Doc> handleDeletes(List<Doc> docs) {
        List<Doc> upserts = new ArrayList<>();
        for (Doc doc : docs) {
            if ("D".equals(doc.actionCode)) {
                try {
                    Long orderId = repository.findOrderIdByNumber(doc.orderNumber);
                    writer.deleteOrder(doc.orderNumber, orderId);
                } catch (Exception e) {
                    logger.error(TAG + " 删除订单失败 orderNumber=" + doc.orderNumber + " err=" + e.getMessage(), e);
                }
            } else {
                upserts.add(doc);
            }
        }
        return upserts;
    }

    private void syncDocuments(JSONObject root, List<Doc> docs) throws ScriptBusinessException {
        References refs = repository.prefetch(docs);
        List<MessageCenter__c> notifications = new ArrayList<>();
        PendingChanges<PendingOrder> headers = new PendingChanges<>();
        prepareHeaders(root, docs, refs, headers);
        int failCount = headers.buildFailures + writer.writeOrders(headers.inserts, true);
        failCount += writer.writeOrders(headers.updates, false);

        // 先拿到订单 ID，再更新源报价单及特价申请单。
        int quoteFailures = writer.writeBackSourceQuotes(docs, refs.quotes.values(), notifications);
        writer.writeBackSpecialOrders(docs);
        repository.prefetchDetails(docs, refs);
        PendingChanges<PendingDetail> details = prepareDetails(docs, refs, notifications);
        int lineFailures = details.buildFailures + writer.writeDetails(details.inserts, true);
        lineFailures += writer.writeDetails(details.updates, false);

        try {
            subscriptionNotifications.append(details.updates, notifications);
        } catch (Exception e) {
            logger.error(TAG + " 汇总订单行订阅通知失败", e);
        }
        try {
            transferNotifications.append(headers.inserts, details.inserts, details.updates, refs.quotes, notifications);
        } catch (Exception e) {
            logger.error(TAG + " 汇总转单期望发货日期通知失败", e);
        }
        MESSAGES.insertAll(notifications);
        logger.info(TAG + " 推送完成: total=" + docs.size() + " success=" + (docs.size() - failCount)
                + " fail=" + failCount + " 明细失败=" + lineFailures + " 源报价单回写失败=" + quoteFailures);
    }

    private void prepareHeaders(JSONObject root, List<Doc> docs, References refs,
                               PendingChanges<PendingOrder> headers) {
        for (Doc doc : docs) {
            try {
                PendingOrder pending = mapper.buildOrder(root, doc, refs);
                headers.add(pending, pending.order.getId());
            } catch (Exception e) {
                headers.buildFailures++;
                logger.error(TAG + " 订单构建失败 orderNumber=" + doc.orderNumber + " err=" + e.getMessage(), e);
            }
        }
    }

    private PendingChanges<PendingDetail> prepareDetails(List<Doc> docs, References refs,
                                                         List<MessageCenter__c> notifications) {
        PendingChanges<PendingDetail> details = new PendingChanges<>();
        for (Doc doc : docs) {
            if (doc.orderId == null || doc.details == null) {
                continue;
            }
            Map<Integer, ExistingDetail> existing = refs.details.getOrDefault(doc.orderId, Collections.emptyMap());
            logger.info(TAG + " 订单已有明细: orderNumber=" + doc.orderNumber + ", orderId=" + doc.orderId
                    + ", 已有行数=" + existing.size() + ", SAP报文行数=" + doc.details.size());
            for (int i = 0; i < doc.details.size(); i++) {
                JSONObject item = doc.details.getJSONObject(i);
                if (item == null) {
                    continue;
                }
                try {
                    PendingDetail line = mapper.buildDetail(doc, item, existing, refs, notifications);
                    if (!details.addLine(line, line.detail.getId(), doc.orderId, line.posKey)) {
                        logger.warn(TAG + " 同批重复行号，跳过: orderNumber=" + doc.orderNumber + ", 行号=" + line.posKey);
                    }
                } catch (Exception e) {
                    details.buildFailures++;
                    logger.error(TAG + " 明细构建失败 orderNumber=" + doc.orderNumber + " 行号="
                            + item.getString("POSICION") + " err=" + e.getMessage(), e);
                }
            }
        }
        return details;
    }
}
