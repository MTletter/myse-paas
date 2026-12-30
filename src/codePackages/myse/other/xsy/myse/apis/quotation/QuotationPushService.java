package other.xsy.myse.apis.quotation;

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

public class QuotationPushService extends QuotationPushSupport {
    private final QuotationPushRepository repository = new QuotationPushRepository();
    private final QuotationPushMapper mapper = new QuotationPushMapper();
    private final QuotationPushWriter writer = new QuotationPushWriter();

    public String execute(String body) {
        try {
            if (body == null || body.isEmpty()) {
                logger.warn(TAG + " 请求体为空，忽略");
            } else {
                JSONObject root = JSON.parseObject(body);
                List<Doc> docs = SapDocumentParser.QUOTATION.parse(root, Doc::new);
                if (docs.isEmpty()) {
                    logger.warn(TAG + " 无有效报价单，忽略");
                }
                List<Doc> upserts = handleDeletes(docs);
                if (!upserts.isEmpty()) {
                    syncDocuments(upserts);
                }
            }
        } catch (Exception e) {
            logger.error(TAG + " 推送报价单处理异常", e);
        }
        return HttpUtil.success(null).toJSONString();
    }

    private List<Doc> handleDeletes(List<Doc> docs) {
        List<Doc> upserts = new ArrayList<>();
        for (Doc doc : docs) {
            if ("D".equals(doc.actionCode)) {
                logger.info(TAG + " 删除操作（当前未执行删除）: quoteNumber=" + doc.orderNumber);
            } else {
                upserts.add(doc);
            }
        }
        return upserts;
    }

    private void syncDocuments(List<Doc> docs) throws ScriptBusinessException {
        References refs = repository.prefetch(docs);
        List<MessageCenter__c> notifications = new ArrayList<>();
        PendingChanges<PendingQuote> headers = new PendingChanges<>();
        prepareHeaders(docs, refs, headers);
        int failCount = headers.buildFailures + writer.writeQuotes(headers.inserts, true, notifications);
        failCount += writer.writeQuotes(headers.updates, false, notifications);

        writer.writeBackSpecialOrders(docs);
        repository.prefetchDetails(docs, refs);
        PendingChanges<PendingDetail> details = prepareDetails(docs, refs);
        int lineFailures = details.buildFailures + writer.writeDetails(details.inserts, true);
        lineFailures += writer.writeDetails(details.updates, false);
        MESSAGES.insertAll(notifications);
        logger.info(TAG + " 推送完成: total=" + docs.size() + " success=" + (docs.size() - failCount)
                + " fail=" + failCount + " 明细失败=" + lineFailures);
    }

    private void prepareHeaders(List<Doc> docs, References refs,
                               PendingChanges<PendingQuote> headers) {
        for (Doc doc : docs) {
            try {
                PendingQuote pending = mapper.buildQuote(doc, refs);
                headers.add(pending, pending.quote.getId());
            } catch (Exception e) {
                headers.buildFailures++;
                logger.error(TAG + " 报价单构建失败 quoteNumber=" + doc.orderNumber + " err=" + e.getMessage(), e);
            }
        }
    }

    private PendingChanges<PendingDetail> prepareDetails(List<Doc> docs, References refs) {
        PendingChanges<PendingDetail> details = new PendingChanges<>();
        for (Doc doc : docs) {
            if (doc.quoteId == null || doc.details == null) {
                continue;
            }
            Map<String, ExistingDetail> existing = refs.details.getOrDefault(doc.quoteId, Collections.emptyMap());
            logger.info(TAG + " 报价单已有明细: quoteNumber=" + doc.orderNumber + ", quoteId=" + doc.quoteId
                    + ", 已有行数=" + existing.size() + ", SAP报文行数=" + doc.details.size());
            for (int i = 0; i < doc.details.size(); i++) {
                JSONObject item = doc.details.getJSONObject(i);
                if (item == null) {
                    continue;
                }
                try {
                    PendingDetail line = mapper.buildDetail(doc, item, existing, refs);
                    if (!details.addLine(line, line.detail.getId(), doc.quoteId, line.posKey)) {
                        logger.warn(TAG + " 同批重复行号，跳过: quoteNumber=" + doc.orderNumber + ", 行号=" + line.posKey);
                    }
                } catch (Exception e) {
                    details.buildFailures++;
                    logger.error(TAG + " 明细构建失败 quoteNumber=" + doc.orderNumber + " 行号="
                            + item.getString("POSICION") + " err=" + e.getMessage(), e);
                }
            }
        }
        return details;
    }
}
