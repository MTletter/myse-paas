package other.xsy.myse.apis.order;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.MessageCenter__c;
import com.rkhd.platform.sdk.data.model.Order__c;
import com.rkhd.platform.sdk.data.model.OrderDetail__c;
import org.apache.commons.lang.StringUtils;
import other.xsy.myse.utils.GlobalPickHelper;
import java.util.*;

import other.xsy.myse.apis.*;

/** 报文解析与实体构造；保持原接口处理顺序与异常规则。 */
final class OrderPushMapper extends OrderPushSupport {
    private static final int LINE_STATUS_FULLY_REJECTED = 7;

    private final OrderPushService context;

    OrderPushMapper(OrderPushService context) {
        this.context = context;
    }

    PendingOrder buildOrder(JSONObject root, Doc doc, JSONObject existing, Map<String, Long> accountMap,
                                    Map<String, Long> saleOrgMap, Map<String, JSONObject> quoteMap,
                                    Map<String, Integer> orderStatusOpts,
                                    Map<String, Long> shipToMap) {
        JSONObject hdr = doc.hdr;
        boolean isUpdate = existing != null;
        Order__c o = new Order__c();

        // 验证人（USERNAME→userName__c 文本字段，直接存 SAP 登录号，如 SESA484200）
        String userName = trimToNull(asString(hdr, "USERNAME"));
        // 创建人：先用通用选项集(cjr__c)按 apiKey 匹配 → 命中取 label（如 NEW_MYSE_SYS → MYSE），
        //        未命中则原样填 SAP 传的值（老板 2026-10-22 口径）
        //        注意：只影响创建人字段，userName__c（验证人）仍存 SAP 原值
        String creator = GlobalPickHelper.matchGlobalPick(GlobalPickHelper.PICK_CREATOR, userName);

        if (isUpdate) {
            o.setId(existing.getLong("id"));
            doc.orderId = o.getId();
        } else {
            o.setEntityType(ORDER_BUSI_TYPE);
            o.setCreator__c(creator);
        }

        if (existing != null && StringUtils.isBlank(existing.getString("creator__c"))) {
            o.setCreator__c(creator);
        }

        o.setOrderNumberAutoGenerate__c(doc.orderNumber);

        o.setUserName__c(userName);

        // 报价单（VGBEL=前置凭证号，即源报价单号）→ quotation__c（lookup quote__c，按 quoteNumberAutoGenerate__c 反查）
        String vgbel = trimToNull(asString(hdr, "VGBEL"));
        // 保留 SAP 报价号文本用于追溯，关联值随本次报文重新解析。
        o.setAttribute("qtText__c", vgbel);
        JSONObject quote = vgbel == null || quoteMap == null ? null : quoteMap.get(vgbel);
        Long quoteId = quote == null ? null : quote.getLong("id");
        o.setQuotation__c(quoteId);
        if (quoteId != null) {
            // 负责人沿用源报价单负责人。
            Long quoteOwnerId = quote.getLong("ownerId");
            if (quoteOwnerId != null) {
                o.setOwnerId(quoteOwnerId);
            }
            // relevantOrder__c 等订单写入拿到 ID 后回写。
            doc.sourceQuoteId = quoteId;
            doc.verifierName = userName;
            String quoteVerifier = trimToNull(quote.getString("verifier__c"));
            if (quoteVerifier != null) {
                doc.sourceQuoteVerifier = quoteVerifier;
                if (!isUpdate || StringUtils.isBlank(existing.getString("creator__c"))) {
                    o.setCreator__c(quoteVerifier);
                }
                logger.info(TAG + " 源报价单已有验证人: orderNumber=" + doc.orderNumber
                        + ", quoteId=" + quoteId + ", verifier=" + quoteVerifier);
            }
        } else if (vgbel != null) {
            logger.info(TAG + " 未找到源报价单 quote__c: quoteNumberAutoGenerate__c=" + vgbel + "（VGBEL，仅存文本）");
        }

        // 凭证编号（根 E_DOCNUMBER，文本字段直接存）
        String docNum = trimToNull(asString(root, "E_DOCNUMBER"));
        if (docNum == null) {
            docNum = trimToNull(asString(hdr, "E_DOCNUMBER"));
        }
        o.setE_Docnumber__c(docNum);

        // 销售组织（E_BUKRS 原值及 CRM 关联）。
        o.setE_Bukrs__c(doc.bukrs);
        Long saleOrgId = doc.bukrs == null ? null : saleOrgMap.get(doc.bukrs);
        o.setSaleOrg__c(saleOrgId);
        if (doc.bukrs != null && saleOrgId == null) {
            logger.warn(TAG + " 未找到销售组织 saleorg__c: companyCode__c=" + doc.bukrs);
        }

        // 售达方缺失时兼容历史报文从 CUSTOMERID 读取。
        String purchaser = trimToNull(asString(hdr, "PURCHASERID"));
        String shipToCode = trimToNull(asString(hdr, "CUSTOMERID"));
        if (!hdr.containsKey("PURCHASERID")) {
            purchaser = shipToCode;
        }
        Long accountId = purchaser == null ? null : accountMap.get(normalizeKunnr(purchaser));
        o.setPurchaseId__c(accountId);
        doc.accountId = accountId;
        if (purchaser != null && accountId == null) {
            logger.warn(TAG + " 未找到账户 account: kunnr__c=" + purchaser);
        }
        Long shipToId = shipToCode == null || accountId == null || shipToMap == null ? null
                : shipToMap.get(shipToKey(accountId, shipToCode));
        o.setShipTo__c(shipToId);
        if (shipToCode != null && accountId != null && shipToId == null) {
            logger.warn(TAG + " 未找到发货地址 shipToParty__c: purchaseId__c=" + accountId + ", kunnr__c=" + shipToCode);
        }
        Long shipToAccountId = shipToCode == null ? null : accountMap.get(normalizeKunnr(shipToCode));
        o.setShipToCode__c(shipToAccountId);
        if (shipToCode != null && shipToAccountId == null) {
            logger.warn(TAG + " 未找到送达方账户 account: kunnr__c=" + shipToCode);
        }

        String po = trimToNull(asString(hdr, "PURCHASEORDER"));
        String pmsFlag = trimToNull(asString(hdr, "BSTZD"));
        boolean specialPrice = "ESPA".equals(pmsFlag);
        doc.pmsFlag = pmsFlag;
        doc.pmsId = specialPrice ? po : null;
        o.setPmsFlag__c(pmsFlag);
        o.setPmsId__c(doc.pmsId);
        o.setPurchaseOrder__c(specialPrice ? trimToNull(asString(hdr, "CUSTOMER_PO")) : po);
        o.setRequireDeliverydate__c(parseDate(asString(hdr, "REQUIREDELIVERYDATE")));

        String credit = trimToNull(asString(hdr, "CREDITSTATUS"));
        Integer creditCode = mapCreditStatus(credit);
        o.setCrediStatus__c(creditCode);
        if (credit != null && creditCode == null) {
            logger.warn(TAG + " 未识别信用状态 CREDITSTATUS=" + credit);
        }
        String orderStatus = trimToNull(asString(hdr, "ORDERSTATUS"));
        Integer orderStatusCode = orderStatus == null || orderStatusOpts == null ? null : orderStatusOpts.get(orderStatus);
        o.setOrderStatus__c(orderStatusCode);
        if (orderStatus != null && orderStatusCode == null) {
            logger.warn(TAG + " 未识别订单状态 ORDERSTATUS=" + orderStatus);
        }

        // TOTALPRICE 为文本字段，保留原有清洗后的数值格式。
        Double total = parseDouble(asString(hdr, "TOTALPRICE"));
        o.setTotalPrice__c(total == null ? null : String.valueOf(total));
        Double totalWith = parseDouble(asString(hdr, "TOTALAMOUNTWITHSURCHARGE"));
        if (totalWith != null) {
            logger.info(TAG + " TOTALAMOUNTWITHSURCHARGE=" + totalWith + "（CRM 无对应字段，仅日志）");
        }
        String projectName = trimToNull(asString(hdr, "PROJECTNAME"));
        o.setProjectName__c(projectName != null ? projectName : trimToNull(asString(hdr, "CASENAME")));
        o.setShipToAddress__c(buildAddress(hdr));
        setSapFlag(o, asString(hdr, "MODIFIABLE"), MODIFIABLE_FIELD_ORDER, doc, null);
        setSapFlag(o, asString(hdr, "ADRESS_MODIFIABLE"), ADRESS_MODIFIABLE_FIELD_ORDER, doc, null);

        // 返回信息 E_RES_ORDERS_LINE.RETURNMESSAGE（如"正确"）：order__c 无对应字段，仅记日志
        if (doc.returnMsg != null) {
            logger.info(TAG + " 返回信息 RETURNMESSAGE=" + doc.returnMsg);
        }

        PendingOrder pending = new PendingOrder();
        pending.o = o;
        pending.doc = doc;
        return pending;
    }

    PendingDetail buildDetail(Doc doc, JSONObject item, Map<Integer, ExistingDetail> existingByPos,
                                      Map<String, Long> productMap, Map<Long, String> priceRestrictions, JSONObject existingOrder,
                                      Map<String, Integer> lineStatusOpts, Map<Integer, String> lineStatusLabels,
                                      List<MessageCenter__c> notifications, Map<String, Long> shipToMap,
                                      Map<String, String> shippingPointDescMap) {
        // 行号(POSICION → posicion__c) 转数字匹配：天然兼容 SAP "00010" 与 CRM "10"
        String pos = trimToNull(asString(item, "POSICION"));
        Integer posKey = parsePosKey(pos);
        if (pos != null && posKey == null) {
            logger.warn(TAG + " 行号无法解析为数字，按新行处理: POSICION=" + pos);
        }
        ExistingDetail existing = posKey != null ? existingByPos.get(posKey) : null;
        Long existingId = existing != null ? existing.id : null;
        boolean isUpdate = existingId != null;

        PendingDetail pd = new PendingDetail();
        pd.doc = doc;
        pd.orderId = doc.orderId;
        pd.posKey = posKey;

        OrderDetail__c d = new OrderDetail__c();
        pd.d = d;
        if (isUpdate) {
            d.setId(existingId);
        } else {
            d.setEntityType(ORDER_DETAIL_BUSI_TYPE);
            d.setOrder__c(doc.orderId);
        }
        if (pos != null) {
            d.setPosicion__c(Integer.parseInt(pos)+"");
        }
        // 订货号（CATALOGNUMBER）→ catelogNumber__c（lookup product，按 productCode__c 反查）
        String matNo = trimToNull(asString(item, "CATALOGNUMBER"));
        Long productId = matNo == null ? null : productMap.get(matNo);
        d.setCatelogNumber__c(productId);
        if (priceRestrictions != null) {
            d.setAttribute("attr8__c", priceRestrictions.get(productId));
        }
        if (matNo != null && productId == null) {
            logger.warn(TAG + " 未找到产品 product: productCode__c=" + matNo);
        }

        // SAP BOM 单选项：S=1（父项），I=2（子项）。
        String bom = trimToNull(asString(item, "BOM"));
        Integer bomCode = null;
        if ("S".equalsIgnoreCase(bom)) {
            bomCode = 1;
        } else if ("I".equalsIgnoreCase(bom)) {
            bomCode = 2;
        } else if (bom != null) {
            logger.warn(TAG + " 未识别明细 BOM: orderNumber=" + doc.orderNumber + ", 行号=" + pos + ", BOM=" + bom);
        }
        d.setBom__c(bomCode);

        // 通知接收方：账户取库里订单的 purchaseId__c（新单则取本次落库值），负责人取库里订单 ownerId
        Long accountId = existingOrder == null ? null : existingOrder.getLong("purchaseId__c");
        Long ownerId = existingOrder == null ? null : existingOrder.getLong("ownerId");

        // 有拒绝原因时状态以全部拒单为准，其余按 SAP 状态映射。
        String rejectionReason = trimToNull(asString(item, "ABGRU"));
        d.setAbgru__c(rejectionReason);
        String lineStatus = trimToNull(asString(item, "LINEITEMSTATUS"));
        Integer code = lineStatus == null || lineStatusOpts == null ? null : lineStatusOpts.get(lineStatus);
        if (rejectionReason != null) {
            code = LINE_STATUS_FULLY_REJECTED;
            logger.info(TAG + " 订单行判定为全部拒单 orderNumber=" + doc.orderNumber + ", 行号=" + pos
                    + ", ABGRU=" + rejectionReason + ", LINEITEMSTATUS=" + lineStatus);
        } else if (lineStatus != null && code == null) {
            logger.warn(TAG + " 未识别订单行状态 LINEITEMSTATUS=" + lineStatus);
        }
        d.setLineItemStatus__c(code);
        if (code != null && isUpdate
                && existing.lineItemStatus__c != null && !existing.lineItemStatus__c.equals(code)) {
            String oldLabel = lineStatusLabels == null ? null : lineStatusLabels.get(existing.lineItemStatus__c);
            String newLabel = lineStatusLabels == null ? null : lineStatusLabels.get(code);
            if (newLabel == null && code == LINE_STATUS_FULLY_REJECTED) {
                newLabel = "全部拒单";
            }
            pd.subscribedStatusChange = "【订阅】订单行:" + doc.orderNumber + "/" + posKey + ",状态从"
                    + (oldLabel != null ? oldLabel : existing.lineItemStatus__c) + "变更为"
                    + (newLabel != null ? newLabel : code);
        }

        // 期望发货日期（COMMITTEDDATE/EDATU → requestedDeliveryDate__c）
        // 变更检测：仅当该行已存在且库里原日期非空、且与本次 SAP 日期不同时，备份旧值并通知
        Long rdd = parseDate(asString(item, "EDATU"));
        pd.rdd = rdd;
        d.setRequestedDeliveryDate__c(rdd);
        if (rdd != null) {
            Long oldDate = existing != null ? existing.requestedDeliveryDate : null;
            if (oldDate != null && !oldDate.equals(rdd)) {
                d.setRequestedDeliveryDateOld__c(oldDate);
                if (isUpdate) {
                    notifications.add(newNotification("【通知】期望发货日期发生变更",
                            "【通知】订单行:" + doc.orderNumber + "/" + posKey + " 的期望发货日期从"
                                    + formatDate(oldDate) + "变更为" + formatDate(rdd),
                            accountId, ownerId, doc.orderNumber, "order__c",6));
                    logger.info(TAG + " 明细行期望发货日期变更: orderNumber=" + doc.orderNumber + ", 行号=" + pos
                            + ", " + formatDate(oldDate) + " → " + formatDate(rdd));
                }
            }
        }

        // 数量（QUANTITY → quantity__c，整型）
        Double qty = parseDouble(asString(item, "QUANTITY"));
        d.setQuantity__c(qty == null ? null : qty.longValue());
        // 未交货数量（BACKORDEREDQUANTITY → backOrderedQuantity__c，文本）
        String backOrder = trimToNull(asString(item, "BACKORDEREDQUANTITY"));
        d.setBackOrderedQuantity__c(backOrder);
        // 已发货数量（SHIPPEDQUANTITY → shippedQuantity__c，整型）
        Double shipped = parseDouble(asString(item, "SHIPPEDQUANTITY"));
        d.setShippedQuantity__c(shipped == null ? null : shipped.longValue());

        // 列表价(含税)：PROFILEPRICE → unitnetprice__c
        Double listPrice = parseDouble(asString(item, "PROFILEPRICE"));
        d.setUnitnetprice__c(listPrice);
        // 折扣后单价(含税)：UNITNETPRICE → profilePrice__c
        Double unitNetPrice = parseDouble(asString(item, "UNITNETPRICE"));
        d.setProfilePrice__c(unitNetPrice);
        // 折扣后总价合计(含税)：EXTENDEDPROFILEPRICE → extendedProfilePrice__c
        Double ext = parseDouble(asString(item, "EXTENDEDPROFILEPRICE"));
        d.setExtendedProfilePrice__c(ext);
        // 折扣（下浮点）：GLOBALDISCOUNT → discountPercentage__c（直接存 SAP 下浮点原值，如 47.50）
        Double disc = parseDouble(asString(item, "DISCOUNTPERCENTAGE"));
        d.setDiscountPercentage__c(disc);
        // 销售单位：SALES_UNIT → sales_Unit__c（本订单对象为【文本】字段，直接存原始值如 "PC"）
        String salesUnit = trimToNull(asString(item, "SALES_UNIT"));
        d.setSales_Unit__c(salesUnit);
        //量够下浮/库存折扣（下浮点）
        Double disc03a = parseDouble(asString(item, "DISCOUNTK03A"));
        d.setDiscountk03c__c(disc03a);
        //订单直降（下浮点）
        Double disc03b = parseDouble(asString(item, "DISCOUNTK03B"));
        d.setDiscountk03b__c(disc03b);
        //年奖抵扣金额	YEARLYDISCOUNT
        Double yearlydiscount = parseDouble(asString(item, "YEARLYDISCOUNT"));
        d.setYearlyDiscount__c(yearlydiscount);
        //季度抵扣金额	QUARTYBONUSDIS2
        Double monthlydiscount = parseDouble(asString(item, "MONTHLYDISCOUNT"));
        d.setQuartyBonusdis2__c(monthlydiscount);
        //月度抵扣金额	PCP_BONUS
        Double pcpBonus = parseDouble(asString(item, "PCP_BONUS"));
        d.setMonthlyDiscount__c(pcpBonus);
        //库存属性
        String flag = asString(item, "COMMERCIAL_FLAG");
        d.setInventoryAttribute__c(flag);

        // 预计交货日期（PROMISEDATE → promiseDate__c
        Long promiseDate = parseDate(asString(item, "RESCHEDULEDATE"));
        pd.pd = promiseDate;
        d.setPromiseDate__c(promiseDate);
        if (isUpdate && promiseDate != null && existing.promiseDate != null && !existing.promiseDate.equals(promiseDate)) {
            pd.subscribedPromiseDateChange = "【订阅】订单行:" + doc.orderNumber + "/" + posKey + " 的预计交货日期从"
                    + formatDate(existing.promiseDate) + "变更为" + formatDate(promiseDate);
        }

        // SAP 业务标识（文本字段，原样存 SAP 值）
        // mtvfp（明细-是否有库存）→ orderDetail__c.mtvfp__c
        setSapFlag(d, asString(item, "MTVFP"), MTVFP_FIELD_DETAIL, doc, pos);
        // MODIFIABLE（明细-是否可以修改日期）→ orderDetail__c.modifiable__c
        setSapFlag(d, asString(item, "MODIFIABLE"), MODIFIABLE_FIELD_DETAIL, doc, pos);
        // ADRESS_MODIFIABLE（明细-是否可以修改地址）→ orderDetail__c.adress_Modifiable__c
        setSapFlag(d, asString(item, "ADRESS_MODIFIABLE"), ADRESS_MODIFIABLE_FIELD_DETAIL, doc, pos);

        // 地址与送达方关联共用客户号。明细未提供字段时回退到表头，显式空值不回退。
        String itemShipToCode = itemCustomerCode(item);
        if (!item.containsKey("CUSTOMERID") && !item.containsKey("ITEMCUSTOMERID")) {
            itemShipToCode = trimToNull(asString(doc.hdr, "CUSTOMERID"));
        }
        d.setShipToAddress__c(buildAddress(item, itemShipToCode));
        Long detailAccountId = doc.accountId;
        Long shipToId = itemShipToCode == null || detailAccountId == null || shipToMap == null ? null
                : shipToMap.get(shipToKey(detailAccountId, itemShipToCode));
        d.setCustomerId__c(shipToId);
        if (itemShipToCode != null && detailAccountId != null && shipToId == null) {
            logger.warn(TAG + " 未找到发货地址 shipToParty__c: purchaseId__c=" + detailAccountId
                    + " kunnr__c=" + itemShipToCode + "（明细行送达方）");
        }

        // 发运地点：SAP VSTEL → 发运地点(shippingPoint__c) 按名称匹配 → 存发运地点描述
        //   匹配到 → shippingPoint__c 存该发运地点的 shipToDesc__c（发运地点描述）
        //   未匹配 → 保留 SAP 原始 VSTEL 值，不丢数据
        String vstel = trimToNull(asString(item, "VSTEL"));
        String shipPointDesc = vstel == null || shippingPointDescMap == null ? null
                : trimToNull(shippingPointDescMap.get(vstel.toUpperCase(Locale.ROOT)));
        d.setShippingPoint__c(shipPointDesc == null ? vstel : shipPointDesc);
        if (vstel != null && shipPointDesc == null) {
            logger.warn(TAG + " 发运地点未匹配到 shippingPoint__c，保留 SAP 原值: orderNumber="
                    + doc.orderNumber + ", 行号=" + pos + ", VSTEL=" + vstel);
        }

        return pd;
    }
}
