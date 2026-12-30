package other.xsy.myse.apis.order;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.MessageCenter__c;
import com.rkhd.platform.sdk.data.model.OrderDetail__c;
import com.rkhd.platform.sdk.data.model.Order__c;
import org.apache.commons.lang.StringUtils;
import other.xsy.myse.apis.push.PushNotifications;
import other.xsy.myse.utils.GlobalPickHelper;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static other.xsy.myse.apis.push.SapDocumentValues.buildAddress;
import static other.xsy.myse.apis.push.SapDocumentValues.decimal;
import static other.xsy.myse.apis.push.SapDocumentValues.formatDate;
import static other.xsy.myse.apis.push.SapDocumentValues.itemCustomerCode;
import static other.xsy.myse.apis.push.SapDocumentValues.normalizeKunnr;
import static other.xsy.myse.apis.push.SapDocumentValues.parseDate;
import static other.xsy.myse.apis.push.SapDocumentValues.projectName;
import static other.xsy.myse.apis.push.SapDocumentValues.quantity;
import static other.xsy.myse.apis.push.SapDocumentValues.text;
import static other.xsy.myse.apis.push.SapDocumentValues.trimToNull;

final class OrderPushMapper extends OrderPushSupport {
    private static final int LINE_STATUS_FULLY_REJECTED = 7;

    PendingOrder buildOrder(JSONObject root, Doc doc, References refs) {
        JSONObject existing = refs.orders.get(doc.orderNumber);
        JSONObject header = doc.header;
        Order__c order = new Order__c();
        String userName = text(header, "USERNAME");
        String creator = GlobalPickHelper.matchGlobalPick(GlobalPickHelper.PICK_CREATOR, userName);
        if (existing == null) {
            order.setEntityType(ORDER_BUSI_TYPE);
        } else {
            order.setId(existing.getLong("id"));
            doc.orderId = order.getId();
        }
        boolean fillCreator = existing == null || StringUtils.isBlank(existing.getString("creator__c"));
        if (fillCreator) {
            order.setCreator__c(creator);
        }
        order.setOrderNumberAutoGenerate__c(doc.orderNumber);
        order.setUserName__c(userName);
        mapSourceQuote(order, doc, refs, fillCreator);

        // 凭证编号（根 E_DOCNUMBER，文本字段直接存）
        String docNum = text(root, "E_DOCNUMBER");
        if (docNum == null) {
            docNum = text(header, "E_DOCNUMBER");
        }
        order.setE_Docnumber__c(docNum);
        mapCustomers(order, doc, refs);

        String po = text(header, "PURCHASEORDER");
        String pmsFlag = text(header, "BSTZD");
        boolean specialPrice = "ESPA".equals(pmsFlag);
        doc.pmsFlag = pmsFlag;
        doc.pmsId = specialPrice ? po : null;
        order.setPmsFlag__c(pmsFlag);
        order.setPmsId__c(doc.pmsId);
        order.setPurchaseOrder__c(specialPrice ? text(header, "CUSTOMER_PO") : po);
        order.setRequireDeliverydate__c(parseDate(header.getString("REQUIREDELIVERYDATE")));
        mapOrderStatus(order, header, refs);

        // TOTALPRICE 为文本字段，保留原有清洗后的数值格式。
        Double total = decimal(header, "TOTALPRICE", TAG);
        order.setTotalPrice__c(total == null ? null : String.valueOf(total));
        Double totalWith = decimal(header, "TOTALAMOUNTWITHSURCHARGE", TAG);
        if (totalWith != null) {
            logger.info(TAG + " TOTALAMOUNTWITHSURCHARGE=" + totalWith + "（CRM 无对应字段，仅日志）");
        }
        order.setProjectName__c(projectName(header));
        order.setShipToAddress__c(buildAddress(header));
        setSapFlag(order, header.getString("MODIFIABLE"), MODIFIABLE_FIELD_ORDER, doc, null);
        setSapFlag(order, header.getString("ADRESS_MODIFIABLE"), ADRESS_MODIFIABLE_FIELD_ORDER, doc, null);

        // 返回信息 E_RES_ORDERS_LINE.RETURNMESSAGE（如"正确"）：order__c 无对应字段，仅记日志
        if (doc.returnMsg != null) {
            logger.info(TAG + " 返回信息 RETURNMESSAGE=" + doc.returnMsg);
        }

        PendingOrder pending = new PendingOrder();
        pending.order = order;
        pending.doc = doc;
        return pending;
    }

    private void mapSourceQuote(Order__c order, Doc doc, References refs, boolean fillCreator) {
        String vgbel = text(doc.header, "VGBEL");
        order.setAttribute("qtText__c", vgbel);
        JSONObject quote = vgbel == null ? null : refs.quotes.get(vgbel);
        Long quoteId = quote == null ? null : quote.getLong("id");
        order.setQuotation__c(quoteId);
        if (quoteId == null) {
            if (vgbel != null) {
                logger.info(TAG + " 未找到源报价单 quote__c: quoteNumberAutoGenerate__c=" + vgbel + "（VGBEL，仅存文本）");
            }
            return;
        }
        Long ownerId = quote.getLong("ownerId");
        if (ownerId != null) {
            order.setOwnerId(ownerId);
        }
        // 等订单写入拿到 ID 后再回写源报价单。
        doc.sourceQuoteId = quoteId;
        doc.verifierName = order.getUserName__c();
        doc.sourceQuoteVerifier = text(quote, "verifier__c");
        if (doc.sourceQuoteVerifier != null) {
            if (fillCreator) {
                order.setCreator__c(doc.sourceQuoteVerifier);
            }
            logger.info(TAG + " 源报价单已有验证人: orderNumber=" + doc.orderNumber
                    + ", quoteId=" + quoteId + ", verifier=" + doc.sourceQuoteVerifier);
        }
    }

    private void mapCustomers(Order__c order, Doc doc, References refs) {
        JSONObject header = doc.header;
        // 销售组织（E_BUKRS 原值及 CRM 关联）。
        order.setE_Bukrs__c(doc.bukrs);
        Long saleOrgId = doc.bukrs == null ? null : refs.salesOrgs.get(doc.bukrs);
        order.setSaleOrg__c(saleOrgId);
        if (doc.bukrs != null && saleOrgId == null) {
            logger.warn(TAG + " 未找到销售组织 saleorg__c: companyCode__c=" + doc.bukrs);
        }

        // 售达方缺失时兼容历史报文从 CUSTOMERID 读取。
        String purchaser = text(header, "PURCHASERID");
        String shipToCode = text(header, "CUSTOMERID");
        if (!header.containsKey("PURCHASERID")) {
            purchaser = shipToCode;
        }
        Long accountId = purchaser == null ? null : refs.accounts.get(normalizeKunnr(purchaser));
        order.setPurchaseId__c(accountId);
        doc.accountId = accountId;
        if (purchaser != null && accountId == null) {
            logger.warn(TAG + " 未找到账户 account: kunnr__c=" + purchaser);
        }
        Long shipToId = shipToCode == null || accountId == null ? null
                : refs.shipTo.get(shipToKey(accountId, shipToCode));
        order.setShipTo__c(shipToId);
        if (shipToCode != null && accountId != null && shipToId == null) {
            logger.warn(TAG + " 未找到发货地址 shipToParty__c: purchaseId__c=" + accountId + ", kunnr__c=" + shipToCode);
        }
        Long shipToAccountId = shipToCode == null ? null : refs.accounts.get(normalizeKunnr(shipToCode));
        order.setShipToCode__c(shipToAccountId);
        if (shipToCode != null && shipToAccountId == null) {
            logger.warn(TAG + " 未找到送达方账户 account: kunnr__c=" + shipToCode);
        }
    }

    private void mapOrderStatus(Order__c order, JSONObject header, References refs) {
        String credit = text(header, "CREDITSTATUS");
        Integer creditCode = mapCreditStatus(credit);
        order.setCrediStatus__c(creditCode);
        if (credit != null && creditCode == null) {
            logger.warn(TAG + " 未识别信用状态 CREDITSTATUS=" + credit);
        }
        String orderStatus = text(header, "ORDERSTATUS");
        Integer orderStatusCode = orderStatus == null || refs.orderStatus == null ? null : refs.orderStatus.get(orderStatus);
        order.setOrderStatus__c(orderStatusCode);
        if (orderStatus != null && orderStatusCode == null) {
            logger.warn(TAG + " 未识别订单状态 ORDERSTATUS=" + orderStatus);
        }
    }

    PendingDetail buildDetail(Doc doc, JSONObject item, Map<Integer, ExistingDetail> existingByPos,
                              References refs, List<MessageCenter__c> notifications) {
        // 行号(POSICION → posicion__c) 转数字匹配：天然兼容 SAP "00010" 与 CRM "10"
        String pos = text(item, "POSICION");
        Integer posKey;
        try {
            posKey = pos == null ? null : Integer.valueOf(pos);
        } catch (NumberFormatException e) {
            logger.warn(TAG + " 行号无法解析为数字，跳过该行: POSICION=" + pos);
            throw e;
        }
        ExistingDetail existing = posKey != null ? existingByPos.get(posKey) : null;
        Long existingId = existing != null ? existing.id : null;
        boolean isUpdate = existingId != null;

        PendingDetail pending = new PendingDetail();
        pending.doc = doc;
        pending.orderId = doc.orderId;
        pending.posKey = posKey;

        OrderDetail__c detail = new OrderDetail__c();
        pending.detail = detail;
        if (isUpdate) {
            detail.setId(existingId);
        } else {
            detail.setEntityType(ORDER_DETAIL_BUSI_TYPE);
            detail.setOrder__c(doc.orderId);
        }
        if (pos != null) {
            detail.setPosicion__c(String.valueOf(posKey));
        }
        mapProduct(pending, item, refs, pos);
        mapLineStatus(pending, item, existing, refs, pos);
        mapRequestedDate(pending, item, existing, refs.orders.get(doc.orderNumber), notifications);
        mapAmounts(detail, item);

        Long promiseDate = parseDate(item.getString("RESCHEDULEDATE"));
        detail.setPromiseDate__c(promiseDate);
        if (isUpdate && promiseDate != null && existing.promiseDate != null && !existing.promiseDate.equals(promiseDate)) {
            pending.subscribedPromiseDateChange = "【订阅】订单行:" + doc.orderNumber + "/" + posKey + " 的预计交货日期从"
                    + formatDate(existing.promiseDate) + "变更为" + formatDate(promiseDate);
        }

        setSapFlag(detail, item.getString("MTVFP"), MTVFP_FIELD_DETAIL, doc, pos);
        setSapFlag(detail, item.getString("MODIFIABLE"), MODIFIABLE_FIELD_DETAIL, doc, pos);
        setSapFlag(detail, item.getString("ADRESS_MODIFIABLE"), ADRESS_MODIFIABLE_FIELD_DETAIL, doc, pos);
        mapShipping(pending, item, refs, pos);
        return pending;
    }

    private void mapProduct(PendingDetail pending, JSONObject item, References refs, String pos) {
        Doc doc = pending.doc;
        OrderDetail__c detail = pending.detail;
        // 订货号（CATALOGNUMBER）→ catelogNumber__c（lookup product，按 productCode__c 反查）
        String matNo = text(item, "CATALOGNUMBER");
        Long productId = matNo == null ? null : refs.products.get(matNo);
        detail.setCatelogNumber__c(productId);
        if (refs.pricesByOrg != null) {
            Map<Long, String> prices = refs.pricesByOrg.getOrDefault(refs.salesOrgs.get(doc.bukrs), Collections.emptyMap());
            detail.setAttribute("attr8__c", prices.get(productId));
        }
        if (matNo != null && productId == null) {
            logger.warn(TAG + " 未找到产品 product: productCode__c=" + matNo);
        }

        // SAP BOM 单选项：S=1（父项），I=2（子项）。
        String bom = text(item, "BOM");
        Integer bomCode = null;
        if ("S".equalsIgnoreCase(bom)) {
            bomCode = 1;
        } else if ("I".equalsIgnoreCase(bom)) {
            bomCode = 2;
        } else if (bom != null) {
            logger.warn(TAG + " 未识别明细 BOM: orderNumber=" + doc.orderNumber + ", 行号=" + pos + ", BOM=" + bom);
        }
        detail.setBom__c(bomCode);
        detail.setLabel__c(text(item, "LABELLING"));
    }

    private void mapLineStatus(PendingDetail pending, JSONObject item, ExistingDetail existing, References refs, String pos) {
        Doc doc = pending.doc;
        OrderDetail__c detail = pending.detail;
        // 有拒绝原因时状态以全部拒单为准，其余按 SAP 状态映射。
        String rejectionReason = text(item, "ABGRU");
        detail.setAbgru__c(rejectionReason);
        String lineStatus = text(item, "LINEITEMSTATUS");
        Integer code = lineStatus == null || refs.lineStatus == null ? null : refs.lineStatus.get(lineStatus);
        if (rejectionReason != null) {
            code = LINE_STATUS_FULLY_REJECTED;
            logger.info(TAG + " 订单行判定为全部拒单 orderNumber=" + doc.orderNumber + ", 行号=" + pos
                    + ", ABGRU=" + rejectionReason + ", LINEITEMSTATUS=" + lineStatus);
        } else if (lineStatus != null && code == null) {
            logger.warn(TAG + " 未识别订单行状态 LINEITEMSTATUS=" + lineStatus);
        }
        detail.setLineItemStatus__c(code);
        if (code != null && existing != null && existing.id != null
                && existing.lineStatus != null && !existing.lineStatus.equals(code)) {
            String oldLabel = refs.lineLabels == null ? null : refs.lineLabels.get(existing.lineStatus);
            String newLabel = refs.lineLabels == null ? null : refs.lineLabels.get(code);
            if (newLabel == null && code == LINE_STATUS_FULLY_REJECTED) {
                newLabel = "全部拒单";
            }
            pending.subscribedStatusChange = "【订阅】订单行:" + doc.orderNumber + "/" + pending.posKey + ",状态从"
                    + (oldLabel != null ? oldLabel : existing.lineStatus) + "变更为"
                    + (newLabel != null ? newLabel : code);
        }
    }

    private void mapRequestedDate(PendingDetail pending, JSONObject item, ExistingDetail existing,
                                  JSONObject existingOrder, List<MessageCenter__c> notifications) {
        pending.requestedDate = parseDate(item.getString("EDATU"));
        pending.detail.setRequestedDeliveryDate__c(pending.requestedDate);
        Long oldDate = existing == null ? null : existing.requestedDeliveryDate;
        if (pending.requestedDate == null || oldDate == null || oldDate.equals(pending.requestedDate)) {
            return;
        }
        pending.detail.setRequestedDeliveryDateOld__c(oldDate);
        if (existing.id == null) {
            return;
        }
        Long accountId = existingOrder == null ? null : existingOrder.getLong("purchaseId__c");
        Long ownerId = existingOrder == null ? null : existingOrder.getLong("ownerId");
        String number = pending.doc.orderNumber;
        String before = formatDate(oldDate);
        String after = formatDate(pending.requestedDate);
        notifications.add(MESSAGES.create("【通知】期望发货日期发生变更",
                "【通知】订单行:" + number + "/" + pending.posKey + " 的期望发货日期从" + before + "变更为" + after,
                accountId, ownerId, number, "order__c", PushNotifications.STATUS_CHANGED));
        logger.info(TAG + " 明细行期望发货日期变更: orderNumber=" + number + ", 行号=" + text(item, "POSICION")
                + ", " + before + " → " + after);
    }

    private void mapAmounts(OrderDetail__c detail, JSONObject item) {
        detail.setQuantity__c(quantity(item, "QUANTITY", TAG));
        detail.setBackOrderedQuantity__c(text(item, "BACKORDEREDQUANTITY"));
        detail.setShippedQuantity__c(quantity(item, "SHIPPEDQUANTITY", TAG));
        // SAP 列表价和净价与 CRM 字段名交叉，保持现有映射。
        detail.setUnitnetprice__c(decimal(item, "PROFILEPRICE", TAG));
        detail.setProfilePrice__c(decimal(item, "UNITNETPRICE", TAG));
        detail.setExtendedProfilePrice__c(decimal(item, "EXTENDEDPROFILEPRICE", TAG));
        detail.setDiscountPercentage__c(decimal(item, "DISCOUNTPERCENTAGE", TAG));
        detail.setSales_Unit__c(text(item, "SALES_UNIT"));
        detail.setDiscountk03c__c(decimal(item, "DISCOUNTK03A", TAG));
        detail.setDiscountk03b__c(decimal(item, "DISCOUNTK03B", TAG));
        detail.setYearlyDiscount__c(decimal(item, "YEARLYDISCOUNT", TAG));
        detail.setQuartyBonusdis2__c(decimal(item, "MONTHLYDISCOUNT", TAG));
        detail.setMonthlyDiscount__c(decimal(item, "PCP_BONUS", TAG));
        detail.setInventoryAttribute__c(item.getString("COMMERCIAL_FLAG"));
    }

    private void mapShipping(PendingDetail pending, JSONObject item, References refs, String pos) {
        Doc doc = pending.doc;
        OrderDetail__c detail = pending.detail;
        // 地址与送达方关联共用客户号。明细未提供字段时回退到表头，显式空值不回退。
        String itemShipToCode = itemCustomerCode(item);
        if (!item.containsKey("CUSTOMERID") && !item.containsKey("ITEMCUSTOMERID")) {
            itemShipToCode = text(doc.header, "CUSTOMERID");
        }
        detail.setShipToAddress__c(buildAddress(item, itemShipToCode));
        Long detailAccountId = doc.accountId;
        Long shipToId = itemShipToCode == null || detailAccountId == null ? null
                : refs.shipTo.get(shipToKey(detailAccountId, itemShipToCode));
        detail.setCustomerId__c(shipToId);
        if (itemShipToCode != null && detailAccountId != null && shipToId == null) {
            logger.warn(TAG + " 未找到发货地址 shipToParty__c: purchaseId__c=" + detailAccountId
                    + " kunnr__c=" + itemShipToCode + "（明细行送达方）");
        }

        // 发运地点：SAP VSTEL → 发运地点(shippingPoint__c) 按名称匹配 → 存发运地点描述
        String vstel = text(item, "VSTEL");
        String shipPointDesc = vstel == null || refs.shippingPoints == null ? null
                : trimToNull(refs.shippingPoints.get(vstel.toUpperCase(Locale.ROOT)));
        detail.setShippingPoint__c(shipPointDesc == null ? vstel : shipPointDesc);
        if (vstel != null && shipPointDesc == null) {
            logger.warn(TAG + " 发运地点未匹配到 shippingPoint__c，保留 SAP 原值: orderNumber="
                    + doc.orderNumber + ", 行号=" + pos + ", VSTEL=" + vstel);
        }
    }
}
