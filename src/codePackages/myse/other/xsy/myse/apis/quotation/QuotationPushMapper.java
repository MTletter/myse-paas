package other.xsy.myse.apis.quotation;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.QuoteDetail__c;
import com.rkhd.platform.sdk.data.model.Quote__c;
import other.xsy.myse.utils.GlobalPickHelper;
import static other.xsy.myse.utils.JsonValues.parseDateTime;

import java.util.*;

import other.xsy.myse.apis.*;

/** 报文解析与实体构造；保持原接口处理顺序与异常规则。 */
final class QuotationPushMapper extends QuotationPushSupport {
    private final QuotationPushService context;

    QuotationPushMapper(QuotationPushService context) {
        this.context = context;
    }

    PendingQuote buildQuote(Doc doc, JSONObject existing, Map<String, Long> accountMap,
                                    Map<String, Long> saleOrgMap, Map<String, Long> orderMap,
                                    Map<String, Integer> statusOpts, Map<Integer, String> statusLabels) {
        JSONObject hdr = doc.hdr;
        boolean isUpdate = existing != null;

        // 验证人：USERNAME → creatorOne__c（文本，存 SAP 登录号）
        String verifier = trimToNull(hdr.getString("USERNAME"));
        // 创建人：先用通用选项集(cjr__c)按 apiKey 匹配 → 命中取 label（如 NEW_MYSE_SYS → MYSE），
        //        未命中则原样填 SAP 传的值（老板 2026-10-22 口径）
        String creator = GlobalPickHelper.matchGlobalPick(GlobalPickHelper.PICK_CREATOR, verifier);

        Quote__c q = new Quote__c();
        if (isUpdate) {
            q.setId(existing.getLong("id"));
            doc.quoteId = existing.getLong("id");
        } else {
            q.setEntityType(QUOTE_BUSI_TYPE);
        }
        q.setCreatorOne__c(creator);
        q.setQuoteNumberAutoGenerate__c(doc.orderNumber);
        q.setCreatedAt__c(parseDateTime(hdr.getString("CREATIONTIME")));

        // SAP 客户号和公司代码反查 CRM 关联。
        String purchaser = trimToNull(hdr.getString("PURCHASERID"));
        Long accountId = purchaser == null ? null : accountMap.get(String.valueOf(Long.parseLong(purchaser)));
        q.setPurchaserId__c(accountId);
        if (purchaser != null && accountId == null) {
            logger.warn(TAG + " 未找到账户 account: kunnr__c=" + purchaser);
        }
        Long saleOrgId = doc.bukrs == null ? null : saleOrgMap.get(doc.bukrs);
        q.setSalesOrganization__c(saleOrgId);
        if (doc.bukrs != null && saleOrgId == null) {
            logger.warn(TAG + " 未找到销售组织 saleorg__c: companyCode__c=" + doc.bukrs);
        }

        String purchaseOrder = trimToNull(hdr.getString("PURCHASEORDER"));
        String pmsFlag = trimToNull(hdr.getString("BSTZD"));
        boolean specialPrice = "ESPA".equals(pmsFlag);
        doc.pmsFlag = pmsFlag;
        doc.pmsId = specialPrice ? purchaseOrder : null;
        q.setPmsFlag__c(pmsFlag);
        q.setPmsId__c(doc.pmsId);
        q.setPurchaseOrder__c(specialPrice ? null : purchaseOrder);

        // 比较旧状态用于通知。写入值来自本次 SAP ORDERSTATUS。
        PendingQuote pq = new PendingQuote();
        pq.q = q;
        pq.doc = doc;
        String orderStatus = trimToNull(hdr.getString("ORDERSTATUS"));
        Integer newStatus = orderStatus == null || statusOpts == null ? null : statusOpts.get(orderStatus);
        q.setQuoteStatus__c(newStatus);
        if (orderStatus != null && newStatus == null) {
            logger.warn(TAG + " 未识别报价单状态 ORDERSTATUS=" + orderStatus);
        }
        pq.oldStatus = extractStatusValue(existing == null ? null : existing.get("quoteStatus__c"), statusOpts, statusLabels);
        pq.newStatus = newStatus;
        if (statusLabels != null) {
            pq.newStatusLabel = pq.newStatus == null ? null : statusLabels.get(pq.newStatus);
            pq.oldStatusLabel = pq.oldStatus == null ? null : statusLabels.get(pq.oldStatus);
        }

        q.setTotalPrice__c(parseDouble(hdr.getString("TOTALPRICE")));
        q.setTotalAmount__c(parseDouble(hdr.getString("TOTALAMOUNTWITHSURCHARGE")));
        q.setShipToAddress__c(buildAddress(hdr));
        Long statusDate = parseDate(hdr.getString("QOTDATE"));
        q.setStatusDate__c(statusDate);
        q.setTransferOrderDate__c(statusDate);
        String projectName = trimToNull(asString(hdr, "PROJECTNAME"));
        q.setProjectName__c(projectName != null ? projectName : trimToNull(asString(hdr, "CASENAME")));
        q.setSyncDescription__c(doc.returnMsg);

        // 通知接收方：账户取本次落库的 purchaserId__c（没有则取库里旧值），负责人取库里已有负责人
        pq.notifyAccountId = q.getPurchaserId__c() != null ? q.getPurchaserId__c()
                : (existing == null ? null : existing.getLong("purchaserId__c"));
        pq.notifyOwnerId = (existing == null ? null : existing.getLong("ownerId"));
        return pq;
    }

    PendingDetail buildDetail(Doc doc, JSONObject item, Map<String, ExistingDetail> existingByPos,
                              Map<String, Long> productMap, Map<Long, String> priceRestrictions) {
        // 行号(kunnr) → 按 posicion__c 定位已有明细：
        // SAP 侧行号常为 5 位补零形式（00010），CRM 侧可能存在未补零形式（10），
        // 匹配时统一去前导零，避免同一行被判成新行重复创建。
        String pos = trimToNull(item.getString("POSICION"));
        String posKey = normalizePos(pos);
        ExistingDetail existing = posKey != null ? existingByPos.get(posKey) : null;
        Long existingId = existing != null ? existing.id : null;
        boolean isUpdate = existingId != null;

        PendingDetail pd = new PendingDetail();
        pd.doc = doc;
        pd.quoteId = doc.quoteId;
        pd.posKey = posKey;

        QuoteDetail__c d = new QuoteDetail__c();
        pd.d = d;
        if (isUpdate) {
            d.setId(existingId);
        } else {
            d.setEntityType(QUOTE_DETAIL_BUSI_TYPE);
            d.setQuoteId__c(doc.quoteId);
        }
        d.setPosicion__c(pos);
        // 产品：订货号(CATALOGNUMBER) → product.productCode__c 反查 id
        String matNo = trimToNull(item.getString("CATALOGNUMBER"));
        Long productId = matNo == null ? null : productMap.get(matNo);
        d.setCatalogNumber__c(productId);
        if (priceRestrictions != null) {
            d.setAttribute("attr8__c", priceRestrictions.get(productId));
        }
        if (matNo != null && productId == null) {
            logger.warn(TAG + " 未找到产品 product: productCode__c=" + matNo);
        }

        d.setDisCountk03b__c(parseDouble(item.getString("QUARTYBONUSDIS")));
        Double qty = parseDouble(item.getString("QUANTITY"));
        d.setQuantity__c(qty == null ? null : qty.longValue());
        // 列表价和折扣后单价对应历史 CRM 字段名。
        d.setUnitnetPrice__c(parseDouble(item.getString("PROFILEPRICE")));
        d.setProfilePrice__c(parseDouble(item.getString("UNITNETPRICE")));
        d.setExtendedProfilePrice__c(parseDouble(item.getString("EXTENDEDPROFILEPRICE")));
        d.setDisCountPercentage__c(parseDouble(item.getString("DISCOUNTPERCENTAGE")));
        d.setDisCountk03c__c(parseDouble(item.getString("DISCOUNTK03A")));

        String salesUnit = trimToNull(item.getString("SALES_UNIT"));
        Integer unitCode = mapSalesUnit(salesUnit);
        d.setSalesUnit__c(unitCode);
        if (salesUnit != null && unitCode == null) {
            logger.warn(TAG + " 未识别销售单位 SALES_UNIT=" + salesUnit);
        }
        // 期望交货日期：REQUIREDELIVERYDATE → requestedDeliveryDate__c（原误用 COMMITTEDDATE/EDATU）
        // 变更检测：仅当该行已存在且库里原日期非空、且与本次 SAP 日期不同时，
        // 把库里原日期备份到 requestedDeliveryDateOld__c 并通知；未变更则不动该字段。
        Long rdd = parseDate(item.getString("REQUIREDELIVERYDATE"));
        pd.rdd = rdd;
        d.setRequestedDeliveryDate__c(rdd);
        if (rdd != null) {
            Long oldDate = existing != null ? existing.requestedDeliveryDate : null;
            if (oldDate != null && !oldDate.equals(rdd)) {
                d.setRequestedDeliveryDateOld__c(oldDate);
                pd.dateChanged = true;
                logger.info(TAG + " 明细行期望发货日期变更: quoteNumber=" + doc.orderNumber + ", 行号=" + pos
                        + ", " + formatDate(oldDate) + " → " + formatDate(rdd));
            }
        }
        d.setPromiseDate__c(parseDate(item.getString("PROMISEDATE")));
        d.setLeadTime__c(parseDouble(item.getString("LEADTIME")));
        d.setShipToAddress__c(buildAddress(item));
        //库存属性
        String flag = asString(item, "COMMERCIAL_FLAG");
        d.setInventoryAttribute__c(flag);
        return pd;
    }
}
