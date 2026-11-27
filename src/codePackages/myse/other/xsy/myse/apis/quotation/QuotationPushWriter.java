package other.xsy.myse.apis.quotation;

import com.rkhd.platform.sdk.data.model.MessageCenter__c;
import com.rkhd.platform.sdk.data.model.QuoteDetail__c;
import com.rkhd.platform.sdk.data.model.Quote__c;
import com.rkhd.platform.sdk.model.BatchOperateResult;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.service.XObjectService;

import java.util.*;

import other.xsy.myse.apis.*;

/** 批量写入和回写；保持原接口处理顺序与异常规则。 */
final class QuotationPushWriter extends QuotationPushSupport {
    private final QuotationPushService context;

    QuotationPushWriter(QuotationPushService context) {
        this.context = context;
    }

    int writeQuotes(List<PendingQuote> pendings, boolean isInsert, List<MessageCenter__c> notifications) {
        int fail = 0;
        if (pendings.isEmpty()) {
            return fail;
        }
        String opName = isInsert ? "insert" : "update";
        for (int from = 0; from < pendings.size(); from += WRITE_BATCH_SIZE) {
            List<PendingQuote> part = pendings.subList(from, Math.min(from + WRITE_BATCH_SIZE, pendings.size()));
            List<Quote__c> objs = new ArrayList<>();
            for (PendingQuote p : part) {
                objs.add(p.q);
            }
            BatchOperateResult br;
            try {
                br = isInsert
                        ? XObjectService.instance().insert(objs, true)
                        : XObjectService.instance().update(objs);
            } catch (Exception e) {
                logger.error(TAG + " 批量" + opName + "报价单异常 条数=" + part.size() + " err=" + e.getMessage(), e);
                fail += part.size();
                continue;
            }
            boolean batchOk = br != null && Boolean.TRUE.equals(br.getSuccess());
            List<OperateResult> ops = br == null ? null : br.getOperateResults();
            int partFail = 0;
            for (int k = 0; k < part.size(); k++) {
                PendingQuote p = part.get(k);
                OperateResult r = (ops != null && k < ops.size()) ? ops.get(k) : null;
                if (batchOk && r != null && Boolean.TRUE.equals(r.getSuccess())) {
                    Long id = isInsert ? r.getDataId() : p.q.getId();
                    if (id != null) {
                        p.q.setId(id);
                        p.doc.quoteId = id;
                        // 报价单状态变更：仅在已存在的报价单状态发生跳变时发通知
                        if (!isInsert && p.oldStatus != null && p.newStatus != null && !p.oldStatus.equals(p.newStatus)) {
                            String oldLabel = p.oldStatusLabel != null ? p.oldStatusLabel : String.valueOf(p.oldStatus);
                            String newLabel = p.newStatusLabel != null ? p.newStatusLabel : String.valueOf(p.newStatus);
                            notifications.add(newNotification("【通知】报价单状态发生变更",
                                    "【通知】报价单:" + p.doc.orderNumber + ",状态从" + oldLabel + "变更为" + newLabel,
                                    p.notifyAccountId, p.notifyOwnerId, p.doc.orderNumber, "quote__c",
                                    MSG_STATUS_CHANGED));
                        }
                    } else {
                        partFail++;
                        logger.error(TAG + " 报价单" + opName + "后未获取到 id quoteNumber=" + p.doc.orderNumber);
                    }
                } else {
                    partFail++;
                    String err = !batchOk
                            ? (br == null ? "批量" + opName + "返回 null" : br.getErrorMessage())
                            : (r == null ? "单条结果缺失" : r.getErrorMessage());
                    logger.error(TAG + " 报价单" + opName + "失败 quoteNumber=" + p.doc.orderNumber + " err=" + err);
                }
            }
            fail += partFail;
            logger.info(TAG + " 批量" + opName + "报价单 成功=" + (part.size() - partFail) + "/" + part.size());
        }
        return fail;
    }

    void writeBackSpecialOrders(List<Doc> docs) {
        for (Doc doc : docs) {
            writeBackSpecialOrder(doc.pmsFlag, doc.pmsId, doc.quoteId, doc.orderNumber, true);
        }
    }

    int writeDetails(List<PendingDetail> pendings, boolean isInsert,
                             Map<Long, Map<String, ExistingDetail>> existingByQuote) {
        int fail = 0;
        if (pendings.isEmpty()) {
            return fail;
        }
        String opName = isInsert ? "insert" : "update";
        for (int from = 0; from < pendings.size(); from += WRITE_BATCH_SIZE) {
            List<PendingDetail> part = pendings.subList(from, Math.min(from + WRITE_BATCH_SIZE, pendings.size()));
            List<QuoteDetail__c> objs = new ArrayList<>();
            for (PendingDetail p : part) {
                objs.add(p.d);
            }
            BatchOperateResult br;
            try {
                br = isInsert
                        ? XObjectService.instance().insert(objs, true)
                        : XObjectService.instance().update(objs);
            } catch (Exception e) {
                logger.error(TAG + " 批量" + opName + "明细异常 条数=" + part.size() + " err=" + e.getMessage(), e);
                fail += part.size();
                continue;
            }
            boolean batchOk = br != null && Boolean.TRUE.equals(br.getSuccess());
            List<OperateResult> ops = br == null ? null : br.getOperateResults();
            int ok = 0;
            for (int k = 0; k < part.size(); k++) {
                PendingDetail p = part.get(k);
                OperateResult r = (ops != null && k < ops.size()) ? ops.get(k) : null;
                if (batchOk && r != null && Boolean.TRUE.equals(r.getSuccess())) {
                    ok++;
                    if (isInsert && r.getDataId() != null && p.posKey != null) {
                        Map<String, ExistingDetail> byPos = existingByQuote.get(p.quoteId);
                        if (byPos == null) {
                            byPos = new HashMap<>();
                            existingByQuote.put(p.quoteId, byPos);
                        }
                        ExistingDetail ref = new ExistingDetail();
                        ref.id = r.getDataId();
                        ref.requestedDeliveryDate = p.rdd;
                        byPos.put(p.posKey, ref);
                    }
                    if (p.dateChanged && p.doc != null) {
                        // 期望发货日期变更：按报价单维度累计（整单写完后发一条通知）
                        p.doc.changedCount++;
                    }
                } else {
                    String err = !batchOk
                            ? (br == null ? "批量" + opName + "返回 null" : br.getErrorMessage())
                            : (r == null ? "单条结果缺失" : r.getErrorMessage());
                    logger.error(TAG + " 明细" + opName + "失败 quoteId=" + p.quoteId + " 行号=" + p.posKey + " err=" + err);
                }
            }
            fail += part.size() - ok;
            logger.info(TAG + " 批量" + opName + "明细 成功=" + ok + "/" + part.size());
        }
        return fail;
    }
}
