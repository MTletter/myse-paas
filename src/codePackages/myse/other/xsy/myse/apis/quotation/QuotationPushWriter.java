package other.xsy.myse.apis.quotation;

import com.rkhd.platform.sdk.data.model.MessageCenter__c;
import other.xsy.myse.apis.push.PushBatchWriter;
import other.xsy.myse.apis.push.PushNotifications;
import other.xsy.myse.apis.push.SpecialOrderLink;

import java.util.List;

final class QuotationPushWriter extends QuotationPushSupport {
    int writeQuotes(List<PendingQuote> quotes, boolean insert, List<MessageCenter__c> notifications) {
        return PushBatchWriter.QUOTES.write(quotes, insert, p -> p.quote,
                p -> "quoteNumber=" + p.doc.orderNumber,
                (p, id, aligned) -> {
                    p.doc.quoteId = id;
                    if (!insert) {
                        appendStatusNotice(p, notifications);
                    }
                });
    }

    private void appendStatusNotice(PendingQuote p, List<MessageCenter__c> notifications) {
        if (p.oldStatus == null || p.newStatus == null || p.oldStatus.equals(p.newStatus)) {
            return;
        }
        String oldLabel = p.oldStatusLabel != null ? p.oldStatusLabel : String.valueOf(p.oldStatus);
        String newLabel = p.newStatusLabel != null ? p.newStatusLabel : String.valueOf(p.newStatus);
        notifications.add(MESSAGES.create("【通知】报价单状态发生变更",
                "【通知】报价单:" + p.doc.orderNumber + ",状态从" + oldLabel + "变更为" + newLabel,
                p.notifyAccountId, p.notifyOwnerId, p.doc.orderNumber, "quote__c", PushNotifications.STATUS_CHANGED));
    }

    void writeBackSpecialOrders(List<Doc> docs) {
        for (Doc doc : docs) {
            SpecialOrderLink.QUOTATION.write(doc.pmsFlag, doc.pmsId, doc.quoteId, doc.orderNumber);
        }
    }

    int writeDetails(List<PendingDetail> details, boolean insert) {
        return PushBatchWriter.QUOTE_LINES.write(details, insert, p -> p.detail,
                p -> "quoteId=" + p.quoteId + " 行号=" + p.posKey, (p, id, aligned) -> {});
    }
}
