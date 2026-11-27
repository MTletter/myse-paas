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

        if (userName != null) {
            o.setUserName__c(userName);

        }

        // 报价单（VGBEL=前置凭证号，即源报价单号）→ quotation__c（lookup quote__c，按 quoteNumberAutoGenerate__c 反查）
        String vgbel = trimToNull(asString(hdr, "VGBEL"));
        if (vgbel != null) {
            // 报价单号文本（qtText__c）：不管查不查得到报价单，都先记录报价单号（期初/反查不到时保留追溯），
            // 后续刷数据再回填关联。字段为老板新增，model.jar 无 setter，用 setAttribute 写入。
            o.setAttribute("qtText__c", vgbel);
            JSONObject quote = quoteMap == null ? null : quoteMap.get(vgbel);
            Long quoteId = quote == null ? null : quote.getLong("id");
            if (quoteId != null) {
                o.setQuotation__c(quoteId);
                // 负责人沿用源报价单负责人（预查已带出 ownerId，不再逐条 get）
                Long quoteOwnerId = quote.getLong("ownerId");
                if (quoteOwnerId != null) {
                    o.setOwnerId(quoteOwnerId);
                }
                // 源报价单 id 暂存到 doc：此时订单尚未落库、o.getId() 为空，
                // relevantOrder__c 要等订单写入拿到 id 后再回写（见 writeBackSourceQuotes）
                doc.sourceQuoteId = quoteId;
                doc.verifierName = userName;
                // 报价单已有的验证人：有值 → 报价单保持不动，订单创建人改用它（老板 2026-10-23 口径）
                String quoteVerifier = trimToNull(quote.getString("verifier__c"));
                if (quoteVerifier != null) {
                    doc.sourceQuoteVerifier = quoteVerifier;
                    // 创建人只在「新单」或「库里创建人为空」时写，与本接口既有规则一致
                    if (!isUpdate || StringUtils.isBlank(existing.getString("creator__c"))) {
                        o.setCreator__c(quoteVerifier);
                    }
                    logger.info(TAG + " 源报价单已有验证人，订单创建人沿用之: orderNumber=" + doc.orderNumber
                            + ", quoteId=" + quoteId + ", verifier=" + quoteVerifier);
                }
            } else {
                logger.info(TAG + " 未找到源报价单 quote__c: quoteNumberAutoGenerate__c=" + vgbel + "（VGBEL，仅不关联）");
            }
        }

        // 凭证编号（根 E_DOCNUMBER，文本字段直接存）
        String docNum = trimToNull(asString(root, "E_DOCNUMBER"));
        if (docNum == null) {
            docNum = trimToNull(asString(hdr, "E_DOCNUMBER"));
        }
        if (docNum != null) {
            o.setE_Docnumber__c(docNum);
        }

        // 销售组织（根 E_BUKRS，文本字段直接存 + 按 companyCode__c 反查 saleorg__c → saleOrg__c）
        if (doc.bukrs != null) {
            o.setE_Bukrs__c(doc.bukrs);
            Long saleOrgId = saleOrgMap.get(doc.bukrs);
            if (saleOrgId != null) {
                o.setSaleOrg__c(saleOrgId);
            } else {
                logger.warn(TAG + " 未找到销售组织 saleorg__c: companyCode__c=" + doc.bukrs + "（E_BUKRS），saleOrg__c 不赋值");
            }
        }

        // 账户：按 SAP 售达方客户号 PURCHASERID → account.kunnr__c 反查 account.id
        String purchaser = trimToNull(asString(hdr, "PURCHASERID"));
        if (purchaser == null) {
            purchaser = trimToNull(asString(hdr, "CUSTOMERID"));
        }
        Long accountId = null;
        if (purchaser != null) {
            accountId = accountMap.get(normalizeKunnr(purchaser));
            if (accountId != null) {
                o.setPurchaseId__c(accountId);
                doc.accountId = accountId;   // 明细关联发货地址复用
            } else {
                logger.warn(TAG + " 未找到账户 account: kunnr__c=" + purchaser);
            }
        }

        // 发货地址：送达方 CUSTOMERID + 售达方账户 → shipToParty__c(purchaseId__c + kunnr__c) → shipTo__c
        String shipToCode = trimToNull(asString(hdr, "CUSTOMERID"));
        if (shipToCode != null && accountId != null) {
            Long shipToId = shipToMap == null ? null : shipToMap.get(shipToKey(accountId, shipToCode));
            if (shipToId != null) {
                o.setShipTo__c(shipToId);
            } else {
                logger.warn(TAG + " 未找到发货地址 shipToParty__c: purchaseId__c=" + accountId
                        + " kunnr__c=" + shipToCode + "（CUSTOMERID），shipTo__c 不赋值");
            }
        }

        // 送达方账户：CUSTOMERID（送达方客户号）→ account.kunnr__c 反查 account.id → shipToCode__c（lookup account）
        if (shipToCode != null) {
            Long shipToAccountId = accountMap == null ? null : accountMap.get(normalizeKunnr(shipToCode));
            if (shipToAccountId != null) {
                o.setShipToCode__c(shipToAccountId);
            } else {
                logger.warn(TAG + " 未找到送达方账户 account: kunnr__c=" + shipToCode
                        + "（CUSTOMERID），shipToCode__c 不赋值");
            }
        }

        // 采购编号
        String po = trimToNull(asString(hdr, "PURCHASEORDER"));
        String customerPO=trimToNull(asString(hdr, "CUSTOMER_PO"));
        String pmsFlag = trimToNull(asString(hdr, "BSTZD"));
        if (pmsFlag!=null) {
            o.setPmsFlag__c(pmsFlag);
        }
        if (po != null) {
            if("ESPA".equals(pmsFlag)) { //是特价申请单
                o.setPmsId__c(po);
                o.setPurchaseOrder__c(customerPO);
                // 特价申请单：记录标志 + 特价申请单号，落库后回写特价申请单关联
                doc.pmsFlag = pmsFlag;
                doc.pmsId = po;
            }else{
                o.setPurchaseOrder__c(po);
            }
        }

        // 期望发货日期（REQUIREDELIVERYDATE → requireDeliverydate__c）
        Long rddHdr = parseDate(asString(hdr, "REQUIREDELIVERYDATE"));
        if (rddHdr != null) {
            o.setRequireDeliverydate__c(rddHdr);
        }

        // 信用状态（CREDITSTATUS→crediStatus__c 选项码；SAP 值=选项 label，如 OverNonDP→3）
        String credit = trimToNull(asString(hdr, "CREDITSTATUS"));
        if (credit != null) {
            Integer code = mapCreditStatus(credit);
            if (code != null) {
                o.setCrediStatus__c(code);
            } else {
                logger.warn(TAG + " 未识别信用状态 CREDITSTATUS=" + credit + "，跳过");
            }
        }

        // 订单状态（SAP 传 orderStatus__c 的 optionApiKey，如 O/I/F；运行时从 CRM 元数据换取 optionCode）
        String orderStatus = trimToNull(asString(hdr, "ORDERSTATUS"));
        if (orderStatus != null) {
            Integer code = orderStatusOpts == null ? null : orderStatusOpts.get(orderStatus);
            if (code != null) {
                o.setOrderStatus__c(code);
            } else {
                logger.warn(TAG + " 未识别订单状态 ORDERSTATUS=" + orderStatus + "，跳过");
            }
        }

        // 整单金额（含税）：TOTALPRICE → totalPrice__c（文本字段，存清洗后数值串）
        Double total = parseDouble(asString(hdr, "TOTALPRICE"));
        if (total != null) {
            o.setTotalPrice__c(String.valueOf(total));
        }
        // 含附加费整单金额（CRM 无对应字段，仅日志）
        Double totalWith = parseDouble(asString(hdr, "TOTALAMOUNTWITHSURCHARGE"));
        if (totalWith != null) {
            logger.info(TAG + " TOTALAMOUNTWITHSURCHARGE=" + totalWith + "（CRM 无对应字段，仅日志）");
        }
        //项目名称
        String projectName=asString(hdr, "PROJECTNAME");
        if (total != null) {
            o.setProjectName__c(projectName);
        }
        // 发货地址（SHIPTONAME/ADDRESSLINE1~5/CITY/STATEPROVREGION/POSTALCODE/COUNTRYCODE）
        String ship = buildAddress(hdr);
        if (ship != null) {
            o.setShipToAddress__c(ship);
        }

        // SAP 业务标识（文本字段，原样存 SAP 值）
        // MODIFIABLE（订单-是否可以修改日期）→ order__c.modifiable__c
        setIfPresent(o, asString(hdr, "MODIFIABLE"), MODIFIABLE_FIELD_ORDER, doc);
        // ADRESS_MODIFIABLE（订单-是否可以修改地址）→ order__c.adress_Modifiable__c
        setIfPresent(o, asString(hdr, "ADRESS_MODIFIABLE"), ADRESS_MODIFIABLE_FIELD_ORDER, doc);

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
                                      Map<String, Long> productMap, JSONObject existingOrder,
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
        if (matNo != null) {
            Long productId = productMap.get(matNo);
            if (productId != null) {
                d.setCatelogNumber__c(productId);
            } else {
                logger.warn(TAG + " 未找到产品 product: productCode__c=" + matNo);
            }
        }

        // 通知接收方：账户取库里订单的 purchaseId__c（新单则取本次落库值），负责人取库里订单 ownerId
        Long accountId = existingOrder == null ? null : existingOrder.getLong("purchaseId__c");
        Long ownerId = existingOrder == null ? null : existingOrder.getLong("ownerId");

        // 订单行状态（SAP 传 lineItemStatus__c 的 optionApiKey；运行时从 CRM 元数据换取 optionCode）
        String lineStatus = trimToNull(asString(item, "LINEITEMSTATUS"));
        if (lineStatus != null) {
            Integer code = lineStatusOpts == null ? null : lineStatusOpts.get(lineStatus);
            if (code != null) {
                d.setLineItemStatus__c(code);
                if (isUpdate && Boolean.TRUE.equals(existing.subscribe__c)
                        && existing.lineItemStatus__c != null && !existing.lineItemStatus__c.equals(code)) {
                    String oldLabel = lineStatusLabels == null ? null : lineStatusLabels.get(existing.lineItemStatus__c);
                    String newLabel = lineStatusLabels == null ? null : lineStatusLabels.get(code);
                    notifications.add(newNotification("【订阅通知】订单行状态发送变更",
                            "【订阅】订单行:" + doc.orderNumber + "/" + posKey + ",状态从"
                                    + (oldLabel != null ? oldLabel : existing.lineItemStatus__c) + "变更为"
                                    + (newLabel != null ? newLabel : code),
                            accountId, ownerId, doc.orderNumber, "order__c",2));
                }
            } else {
                logger.warn(TAG + " 未识别订单行状态 LINEITEMSTATUS=" + lineStatus + "，跳过");
            }
        }

        // 期望发货日期（COMMITTEDDATE/EDATU → requestedDeliveryDate__c）
        // 变更检测：仅当该行已存在且库里原日期非空、且与本次 SAP 日期不同时，备份旧值并通知
        Long rdd = parseDate(asString(item, "EDATU"));
        pd.rdd = rdd;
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
            // 库里原日期为空（首次下发）时无"旧日期"可备份，不视为变更、不通知
            d.setRequestedDeliveryDate__c(rdd);
        }

        // 数量（QUANTITY → quantity__c，整型）
        Double qty = parseDouble(asString(item, "QUANTITY"));
        if (qty != null) {
            d.setQuantity__c(qty.longValue());
        }
        // 未交货数量（BACKORDEREDQUANTITY → backOrderedQuantity__c，文本）
        String backOrder = trimToNull(asString(item, "BACKORDEREDQUANTITY"));
        if (backOrder != null) {
            d.setBackOrderedQuantity__c(backOrder);
        }
        // 已发货数量（SHIPPEDQUANTITY → shippedQuantity__c，整型）
        Double shipped = parseDouble(asString(item, "SHIPPEDQUANTITY"));
        if (shipped != null) {
            d.setShippedQuantity__c(shipped.longValue());
        }

        // 列表价(含税)：PROFILEPRICE → unitnetprice__c
        Double listPrice = parseDouble(asString(item, "PROFILEPRICE"));
        if (listPrice != null) {
            d.setUnitnetprice__c(listPrice);
        }
        // 折扣后单价(含税)：UNITNETPRICE → profilePrice__c
        Double unitNetPrice = parseDouble(asString(item, "UNITNETPRICE"));
        if (unitNetPrice != null) {
            d.setProfilePrice__c(unitNetPrice);
        }
        // 折扣后总价合计(含税)：EXTENDEDPROFILEPRICE → extendedProfilePrice__c
        Double ext = parseDouble(asString(item, "EXTENDEDPROFILEPRICE"));
        if (ext != null) {
            d.setExtendedProfilePrice__c(ext);
        }
        // 折扣（下浮点）：GLOBALDISCOUNT → discountPercentage__c（直接存 SAP 下浮点原值，如 47.50）
        Double disc = parseDouble(asString(item, "DISCOUNTPERCENTAGE"));
        if (disc != null) {
            d.setDiscountPercentage__c(disc);
        }
        // 销售单位：SALES_UNIT → sales_Unit__c（本订单对象为【文本】字段，直接存原始值如 "PC"）
        String salesUnit = trimToNull(asString(item, "SALES_UNIT"));
        if (salesUnit != null) {
            d.setSales_Unit__c(salesUnit);
        }
        //量够下浮/库存折扣（下浮点）
        Double disc03a = parseDouble(asString(item, "DISCOUNTK03A"));
        if (disc03a != null) {
            d.setDiscountk03c__c(disc03a);
        }
        //订单直降（下浮点）
        Double disc03b = parseDouble(asString(item, "DISCOUNTK03B"));
        if (disc03b != null) {
            d.setDiscountk03b__c(disc03b);
        }
        //年奖抵扣金额	YEARLYDISCOUNT
        Double yearlydiscount = parseDouble(asString(item, "YEARLYDISCOUNT"));
        if (yearlydiscount != null) {
            d.setYearlyDiscount__c(yearlydiscount);
        }
        //季度抵扣金额	QUARTYBONUSDIS2
        Double monthlydiscount = parseDouble(asString(item, "MONTHLYDISCOUNT"));
        if (monthlydiscount != null) {
            d.setQuartyBonusdis2__c(monthlydiscount);
        }
        //月度抵扣金额	PCP_BONUS
        Double pcpBonus = parseDouble(asString(item, "PCP_BONUS"));
        if (pcpBonus != null) {
            d.setMonthlyDiscount__c(pcpBonus);
        }

        // 预计交货日期（PROMISEDATE → promiseDate__c
        Long promiseDate = parseDate(asString(item, "RESCHEDULEDATE"));
        pd.pd = promiseDate;
        if (promiseDate != null) {
            Long oldPd = existing != null ? existing.promiseDate : null;
            if (oldPd != null && !oldPd.equals(promiseDate)) {
                if (isUpdate && Boolean.TRUE.equals(existing.subscribe__c)) {
                    notifications.add(newNotification("【订阅通知】预计交货日期发生变更",
                            "【订阅】订单行:" + doc.orderNumber + "/" + posKey + " 的预计交货日期从"
                                    + formatDate(oldPd) + "变更为" + formatDate(promiseDate),
                            accountId, ownerId, doc.orderNumber, "order__c",2));
                    logger.info(TAG + " 明细行预计交货日期变更: orderNumber=" + doc.orderNumber + ", 行号=" + pos
                            + ", " + formatDate(oldPd) + " → " + formatDate(promiseDate));
                }
            }
            d.setPromiseDate__c(promiseDate);
        }

        String ship = buildAddress(item);
        if (ship != null) {
            d.setShipToAddress__c(ship);
        }

        // SAP 业务标识（文本字段，原样存 SAP 值）
        // mtvfp（明细-是否有库存）→ orderDetail__c.mtvfp__c
        setIfPresent(d, asString(item, "MTVFP"), MTVFP_FIELD_DETAIL, doc, pos);
        // MODIFIABLE（明细-是否可以修改日期）→ orderDetail__c.modifiable__c
        setIfPresent(d, asString(item, "MODIFIABLE"), MODIFIABLE_FIELD_DETAIL, doc, pos);
        // ADRESS_MODIFIABLE（明细-是否可以修改地址）→ orderDetail__c.adress_Modifiable__c
        setIfPresent(d, asString(item, "ADRESS_MODIFIABLE"), ADRESS_MODIFIABLE_FIELD_DETAIL, doc, pos);

        // 发货地址信息：行级 CUSTOMERID（缺失回退头 CUSTOMERID）+ 售达方账户 → shipToParty__c → customerId__c
        String itemShipToCode = trimToNull(itemCustomerCode(item));
        if (itemShipToCode == null) {
            itemShipToCode = trimToNull(asString(doc.hdr, "CUSTOMERID"));
        }
        Long detailAccountId = doc.accountId != null ? doc.accountId
                : (existingOrder == null ? null : existingOrder.getLong("purchaseId__c"));
        if (itemShipToCode != null && detailAccountId != null) {
            Long shipToId = shipToMap == null ? null : shipToMap.get(shipToKey(detailAccountId, itemShipToCode));
            if (shipToId != null) {
                d.setCustomerId__c(shipToId);
            } else {
                logger.warn(TAG + " 未找到发货地址 shipToParty__c: purchaseId__c=" + detailAccountId
                        + " kunnr__c=" + itemShipToCode + "（明细行 CUSTOMERID），customerId__c 不赋值");
            }
        }

        d.setAbgru__c(asString(item,"ABGRU"));

        // 发运地点：SAP VSTEL → 发运地点(shippingPoint__c) 按名称匹配 → 存发运地点描述
        //   匹配到 → shippingPoint__c 存该发运地点的 shipToDesc__c（发运地点描述）
        //   未匹配 → 保留 SAP 原始 VSTEL 值，不丢数据
        String vstel = trimToNull(asString(item, "VSTEL"));
        if (vstel != null) {
            // ⚠️ 必须转大写查：queryShippingPointDescMap 的 key 是 name.toUpperCase()，
            //    SAP 传小写（b111）时不转大写会匹配不上
            String shipPointDesc = shippingPointDescMap == null ? null
                    : shippingPointDescMap.get(vstel.toUpperCase());
            if (shipPointDesc != null && !shipPointDesc.isEmpty()) {
                d.setShippingPoint__c(shipPointDesc);
            } else {
                d.setShippingPoint__c(vstel);
                logger.warn(TAG + " 发运地点未匹配到 shippingPoint__c，保留 SAP 原值: orderNumber="
                        + doc.orderNumber + ", 行号=" + pos + ", VSTEL=" + vstel);
            }
        }

        return pd;
    }
}
