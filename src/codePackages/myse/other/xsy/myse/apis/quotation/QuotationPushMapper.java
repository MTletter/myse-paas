package other.xsy.myse.apis.quotation;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.QuoteDetail__c;
import com.rkhd.platform.sdk.data.model.Quote__c;
import other.xsy.myse.utils.GlobalPickHelper;

import java.util.Collections;
import java.util.Map;

import static other.xsy.myse.apis.push.SapDocumentValues.buildAddress;
import static other.xsy.myse.apis.push.SapDocumentValues.decimal;
import static other.xsy.myse.apis.push.SapDocumentValues.formatDate;
import static other.xsy.myse.apis.push.SapDocumentValues.parseDate;
import static other.xsy.myse.apis.push.SapDocumentValues.projectName;
import static other.xsy.myse.apis.push.SapDocumentValues.quantity;
import static other.xsy.myse.apis.push.SapDocumentValues.text;
import static other.xsy.myse.utils.JsonValues.parseDateTime;

final class QuotationPushMapper extends QuotationPushSupport {
    PendingQuote buildQuote(Doc doc, References refs) {
        JSONObject existing = refs.quotes.get(doc.orderNumber);
        JSONObject header = doc.header;
        boolean isUpdate = existing != null;

        // 验证人：USERNAME → creatorOne__c（文本，存 SAP 登录号）
        String verifier = text(header, "USERNAME");
        // 创建人：先用通用选项集(cjr__c)按 apiKey 匹配 → 命中取 label（如 NEW_MYSE_SYS → MYSE），
        // 未命中则使用 SAP 原值。
        String creator = GlobalPickHelper.matchGlobalPick(GlobalPickHelper.PICK_CREATOR, verifier);

        Quote__c quote = new Quote__c();
        if (isUpdate) {
            quote.setId(existing.getLong("id"));
            doc.quoteId = existing.getLong("id");
        } else {
            quote.setEntityType(QUOTE_BUSI_TYPE);
        }
        quote.setCreatorOne__c(creator);
        quote.setQuoteNumberAutoGenerate__c(doc.orderNumber);
        quote.setCreatedAt__c(parseDateTime(header.getString("CREATIONTIME")));

        // SAP 客户号和公司代码反查 CRM 关联。
        String purchaser = text(header, "PURCHASERID");
        Long accountId = purchaser == null ? null : refs.accounts.get(String.valueOf(Long.parseLong(purchaser)));
        quote.setPurchaserId__c(accountId);
        if (purchaser != null && accountId == null) {
            logger.warn(TAG + " 未找到账户 account: kunnr__c=" + purchaser);
        }
        Long saleOrgId = doc.bukrs == null ? null : refs.salesOrgs.get(doc.bukrs);
        quote.setSalesOrganization__c(saleOrgId);
        if (doc.bukrs != null && saleOrgId == null) {
            logger.warn(TAG + " 未找到销售组织 saleorg__c: companyCode__c=" + doc.bukrs);
        }

        String purchaseOrder = text(header, "PURCHASEORDER");
        String pmsFlag = text(header, "BSTZD");
        boolean specialPrice = "ESPA".equals(pmsFlag);
        doc.pmsFlag = pmsFlag;
        doc.pmsId = specialPrice ? purchaseOrder : null;
        quote.setPmsFlag__c(pmsFlag);
        quote.setPmsId__c(doc.pmsId);
        quote.setPurchaseOrder__c(specialPrice ? null : purchaseOrder);

        // 比较旧状态用于通知。写入值来自本次 SAP ORDERSTATUS。
        PendingQuote pending = new PendingQuote();
        pending.quote = quote;
        pending.doc = doc;
        String orderStatus = text(header, "ORDERSTATUS");
        Integer newStatus = orderStatus == null || refs.statusValues == null ? null : refs.statusValues.get(orderStatus);
        quote.setQuoteStatus__c(newStatus);
        if (orderStatus != null && newStatus == null) {
            logger.warn(TAG + " 未识别报价单状态 ORDERSTATUS=" + orderStatus);
        }
        pending.oldStatus = extractStatusValue(existing == null ? null : existing.get("quoteStatus__c"), refs.statusValues, refs.statusLabels);
        pending.newStatus = newStatus;
        if (refs.statusLabels != null) {
            pending.newStatusLabel = pending.newStatus == null ? null : refs.statusLabels.get(pending.newStatus);
            pending.oldStatusLabel = pending.oldStatus == null ? null : refs.statusLabels.get(pending.oldStatus);
        }

        quote.setTotalPrice__c(decimal(header, "TOTALPRICE", TAG));
        quote.setTotalAmount__c(decimal(header, "TOTALAMOUNTWITHSURCHARGE", TAG));
        quote.setShipToAddress__c(buildAddress(header));
        Long statusDate = parseDate(header.getString("QOTDATE"));
        if (statusDate != null) {
            quote.setStatusDate__c(statusDate);
            quote.setTransferOrderDate__c(statusDate);
        }
        quote.setProjectName__c(projectName(header));
        quote.setSyncDescription__c(doc.returnMsg);

        // 通知接收方：账户取本次落库的 purchaserId__c（没有则取库里旧值），负责人取库里已有负责人
        pending.notifyAccountId = quote.getPurchaserId__c() != null ? quote.getPurchaserId__c()
                : (existing == null ? null : existing.getLong("purchaserId__c"));
        pending.notifyOwnerId = (existing == null ? null : existing.getLong("ownerId"));
        return pending;
    }

    PendingDetail buildDetail(Doc doc, JSONObject item, Map<String, ExistingDetail> existingByPos,
                              References refs) {
        // SAP 侧行号常为 5 位补零形式（00010），CRM 侧可能存在未补零形式（10），
        // 匹配时统一去前导零，避免同一行被判成新行重复创建。
        String pos = text(item, "POSICION");
        String posKey = normalizePos(pos);
        ExistingDetail existing = posKey != null ? existingByPos.get(posKey) : null;
        Long existingId = existing != null ? existing.id : null;
        boolean isUpdate = existingId != null;

        PendingDetail pending = new PendingDetail();
        pending.quoteId = doc.quoteId;
        pending.posKey = posKey;

        QuoteDetail__c detail = new QuoteDetail__c();
        pending.detail = detail;
        if (isUpdate) {
            detail.setId(existingId);
        } else {
            detail.setEntityType(QUOTE_DETAIL_BUSI_TYPE);
            detail.setQuoteId__c(doc.quoteId);
        }
        detail.setPosicion__c(pos);
        // 产品：订货号(CATALOGNUMBER) → product.productCode__c 反查 id
        String matNo = text(item, "CATALOGNUMBER");
        Long productId = matNo == null ? null : refs.products.get(matNo);
        detail.setCatalogNumber__c(productId);
        if (refs.pricesByOrg != null) {
            Map<Long, String> prices = refs.pricesByOrg.getOrDefault(refs.salesOrgs.get(doc.bukrs), Collections.emptyMap());
            detail.setAttribute("attr8__c", prices.get(productId));
        }
        if (matNo != null && productId == null) {
            logger.warn(TAG + " 未找到产品 product: productCode__c=" + matNo);
        }

        detail.setDisCountk03b__c(decimal(item, "QUARTYBONUSDIS", TAG));
        detail.setQuantity__c(quantity(item, "QUANTITY", TAG));
        // 列表价和折扣后单价对应历史 CRM 字段名。
        detail.setUnitnetPrice__c(decimal(item, "PROFILEPRICE", TAG));
        detail.setProfilePrice__c(decimal(item, "UNITNETPRICE", TAG));
        detail.setExtendedProfilePrice__c(decimal(item, "EXTENDEDPROFILEPRICE", TAG));
        detail.setDisCountPercentage__c(decimal(item, "DISCOUNTPERCENTAGE", TAG));
        detail.setDisCountk03c__c(decimal(item, "DISCOUNTK03A", TAG));

        String salesUnit = text(item, "SALES_UNIT");
        Integer unitCode = mapSalesUnit(salesUnit);
        detail.setSalesUnit__c(unitCode);
        if (salesUnit != null && unitCode == null) {
            logger.warn(TAG + " 未识别销售单位 SALES_UNIT=" + salesUnit);
        }
        // 报价行日期非空且发生变化时保留旧日期。
        Long requestedDate = parseDate(item.getString("REQUIREDELIVERYDATE"));
        if (requestedDate != null) {
            detail.setRequestedDeliveryDate__c(requestedDate);
            Long oldDate = existing != null ? existing.requestedDeliveryDate : null;
            if (oldDate != null && !oldDate.equals(requestedDate)) {
                detail.setRequestedDeliveryDateOld__c(oldDate);
                logger.info(TAG + " 明细行期望发货日期变更: quoteNumber=" + doc.orderNumber + ", 行号=" + pos
                        + ", " + formatDate(oldDate) + " → " + formatDate(requestedDate));
            }
        }
        detail.setPromiseDate__c(parseDate(item.getString("PROMISEDATE")));
        detail.setLeadTime__c(decimal(item, "LEADTIME", TAG));
        detail.setShipToAddress__c(buildAddress(item));
        detail.setInventoryAttribute__c(item.getString("COMMERCIAL_FLAG"));
        return pending;
    }
}
