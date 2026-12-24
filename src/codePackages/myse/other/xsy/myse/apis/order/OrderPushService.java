package other.xsy.myse.apis.order;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.MessageCenter__c;
import other.xsy.myse.utils.HttpUtil;
import other.xsy.myse.utils.QueryUtil;
import java.util.*;

import other.xsy.myse.apis.*;

/** 请求处理阶段编排；保持原接口处理顺序与异常规则。 */
public class OrderPushService extends OrderPushSupport {
    final OrderPushRepository repository = new OrderPushRepository(this);
    final OrderPushMapper mapper = new OrderPushMapper(this);
    final OrderPushWriter writer = new OrderPushWriter(this);
    private final OrderTransferDateNotifications transferNotifications = new OrderTransferDateNotifications(repository);
    private final OrderSubscriptionNotifications subscriptionNotifications = new OrderSubscriptionNotifications(repository);

    public String execute(String body)  {
        try {
            if (body == null || body.isEmpty()) {
                logger.warn(TAG + " 请求体为空，忽略");
                return HttpUtil.success(null).toJSONString();
            }
            JSONObject root = JSON.parseObject(body);

            // ====== 单据容器：兼容两种报文格式 ======
            // 老格式：root 自身就是单据节点（root.T_ZORDER_HDR）
            // 新批量格式：root.T_OUTPUT.item[] 每个元素是一个完整单据，自带控制字段
            //           （E_ACTCODE / E_DOCNUMBER / E_BUKRS / E_RES_ORDERS_LINE 都在元素内部）
            List<JSONObject> containers = new ArrayList<>();
            JSONArray outputItems = getItems(root, "T_OUTPUT");
            if (outputItems != null && !outputItems.isEmpty()) {
                for (int i = 0; i < outputItems.size(); i++) {
                    JSONObject one = outputItems.getJSONObject(i);
                    if (one == null) {
                        logger.warn(TAG + " T_OUTPUT 第 " + i + " 条为空，跳过");
                        continue;
                    }
                    containers.add(one);
                }
                logger.info(TAG + " 报文格式: T_OUTPUT 批量包装, 单据数=" + containers.size());
            } else {
                containers.add(root);
            }

            // ====== 拆分成单条订单（每个容器独立解析控制字段与明细）======
            List<Doc> docs = new ArrayList<>();
            for (JSONObject container : containers) {
                // 控制字段：容器级（老格式即根级，新格式为 T_OUTPUT.item 元素级）
                String actionCode = trimToNull(asString(container, "E_ACTCODE"));
                if (actionCode == null) {
                    actionCode = "A";
                }
                actionCode = actionCode.toUpperCase(Locale.ROOT);
                if (!"A".equals(actionCode) && !"C".equals(actionCode) && !"U".equals(actionCode)
                        && !"D".equals(actionCode)) {
                    logger.warn(TAG + " 未知操作码 E_ACTCODE=" + actionCode + "，按 upsert 处理");
                }

                // T_ZORDER_HDR.item 兼容 单对象（历史报文）/ 数组（批量推送）
                JSONArray hdrs = getItems(container, "T_ZORDER_HDR");
                if (hdrs == null || hdrs.isEmpty()) {
                    logger.warn(TAG + " T_ZORDER_HDR 为空，忽略");
                    continue;
                }
                boolean batchMode = hdrs.size() > 1;
                if (!batchMode) {
                    logger.info(TAG + " 入参(单条): " + other.xsy.myse.utils.ApiLog.summary(container));
                    logger.debug(TAG + " 入参(单条): " + container.toJSONString());
                } else {
                    logger.info(TAG + " 入参(批量): 条数=" + hdrs.size());
                }

                // 容器级共用控制字段（单条场景）
                JSONArray rootDtl = getItems(container, "T_ZORDER_DTL");
                String rootBukrs = trimToNull(asString(container, "E_BUKRS"));
                JSONObject resOrders = container.getJSONObject("E_RES_ORDERS_LINE");
                String rootReturnMsg = resOrders != null ? trimToNull(asString(resOrders, "RETURNMESSAGE")) : null;

                for (int i = 0; i < hdrs.size(); i++) {
                    JSONObject hdr = hdrs.getJSONObject(i);
                    if (hdr == null) {
                        logger.warn(TAG + " T_ZORDER_HDR 第 " + i + " 条为空，跳过");
                        continue;
                    }
                    String orderNumber = trimToNull(asString(hdr, "ORDERNUMBER"));
                    if (orderNumber == null) {
                        orderNumber = trimToNull(asString(container, "E_DOCNUMBER"));
                    }
                    if (orderNumber == null) {
                        logger.error(TAG + " 第 " + i + " 条订单缺少订单号(ORDERNUMBER/E_DOCNUMBER)，跳过");
                        continue;
                    }
                    Doc doc = new Doc();
                    doc.hdr = hdr;
                    doc.orderNumber = orderNumber;
                    doc.actionCode = actionCode;
                    String bukrs = trimToNull(asString(hdr, "E_BUKRS"));
                    doc.bukrs = bukrs != null ? bukrs : rootBukrs;
                    JSONObject r = hdr.getJSONObject("E_RES_ORDERS_LINE");
                    doc.returnMsg = r != null ? trimToNull(asString(r, "RETURNMESSAGE")) : rootReturnMsg;
                    // 明细：优先取 HDR item 内联的 T_ZORDER_DTL；否则取容器级 T_ZORDER_DTL
                    //      （新批量格式的 T_ZORDER_DTL 就在容器级）
                    JSONArray dtl = getItems(hdr, "T_ZORDER_DTL");
                    if (dtl == null) {
                        if (batchMode) {
                            logger.warn(TAG + " 批量模式第 " + i + " 条订单无内联 T_ZORDER_DTL，明细视为空: orderNumber=" + orderNumber);
                        } else {
                            dtl = rootDtl;
                        }
                    }
                    doc.dtl = dtl;
                    docs.add(doc);
                }
            }
            if (docs.isEmpty()) {
                logger.warn(TAG + " 无有效订单，忽略");
                return HttpUtil.success(null).toJSONString();
            }

            // ====== D=删除（逐单删，失败只记 log 不中断其余单据）======
            // 新批量格式下每条单据可有自己的 E_ACTCODE，故按单据分流
            List<Doc> deleteDocs = new ArrayList<>();
            List<Doc> upsertDocs = new ArrayList<>();
            for (Doc doc : docs) {
                if ("D".equals(doc.actionCode)) {
                    deleteDocs.add(doc);
                } else {
                    upsertDocs.add(doc);
                }
            }
            for (Doc doc : deleteDocs) {
                try {
                    writer.deleteOrder(doc.orderNumber);
                    logger.info(TAG + " 删除订单成功: orderNumber=" + doc.orderNumber);
                } catch (Exception e) {
                    logger.error(TAG + " 删除订单失败 orderNumber=" + doc.orderNumber + " err=" + e.getMessage(), e);
                }
            }
            if (upsertDocs.isEmpty()) {
                return HttpUtil.success(null).toJSONString();
            }
            docs = upsertDocs;

            // ====== 预收集业务键 ======
            Set<String> orderNumbers = new HashSet<>();
            Set<String> kunnrs = new HashSet<>();
            Set<String> bukrsSet = new HashSet<>();
            Set<String> vgbels = new HashSet<>();
            Set<String> matNos = new HashSet<>();
            // 发货地址唯一键：送达方客户号 CUSTOMERID（头 + 行，行级缺失时回退头）
            Set<String> shipToCodes = new HashSet<>();
            for (Doc doc : docs) {
                orderNumbers.add(doc.orderNumber);
                if (doc.bukrs != null) {
                    bukrsSet.add(doc.bukrs);
                }
                String vgbel = trimToNull(asString(doc.hdr, "VGBEL"));
                if (vgbel != null) {
                    vgbels.add(vgbel);
                }
                String purchaser = trimToNull(asString(doc.hdr, "PURCHASERID"));

                if (purchaser != null) {
                    kunnrs.add(normalizeKunnr(purchaser));
                }
                String hdrCustomer = trimToNull(asString(doc.hdr, "CUSTOMERID"));
                if (hdrCustomer != null) {
                    shipToCodes.add(normalizeKunnr(hdrCustomer));
                    // 送达方客户号也入 kunnrs，反查 account（供 shipToCode__c 送达方账户赋值）
                    kunnrs.add(normalizeKunnr(hdrCustomer));
                }
                if (doc.dtl != null) {
                    for (int i = 0; i < doc.dtl.size(); i++) {
                        JSONObject item = doc.dtl.getJSONObject(i);
                        if (item == null) {
                            continue;
                        }
                        String matNo = trimToNull(asString(item, "CATALOGNUMBER"));
                        if (matNo != null) {
                            matNos.add(matNo);
                        }
                        String itemCustomer = trimToNull(itemCustomerCode(item));
                        if (itemCustomer != null) {
                            shipToCodes.add(normalizeKunnr(itemCustomer));
                        }
                    }
                }
            }

            // ====== 一次 IN 批量预查询（循环内零反查 SQL）======
            Map<String, JSONObject> orderMap = repository.queryOrdersByNumbers(orderNumbers);
            // 源报价单：一次带出 ownerId，后续不再逐条 get
            Map<String, JSONObject> quoteMap = queryQuotesByNumbers(vgbels);
            Map<String, Long> accountMap = queryIdsByFieldIn("account", "kunnr__c", kunnrs);
            Map<String, Long> saleOrgMap = queryIdsByFieldIn("saleorg__c", "companyCode__c", bukrsSet);
            Map<String, Long> productMap = queryIdsByFieldIn("product", "productCode__c", matNos);
            Map<Long, Map<Long, String>> pricesByOrg = queryPriceRestrictions(productMap.values(), saleOrgMap.values());
            // 发货地址：账户(PURCHASERID 反查的 account) + 送达方(CUSTOMERID) → shipToParty__c
            Map<String, Long> shipToMap = repository.queryShipToPartyIds(accountMap, shipToCodes);

            // 选项集：整请求只取一次
            Map<String, Map<String, Integer>> picklistMap = QueryUtil.getPicklistDescriptionApiKeyToValue("order__c");
            Map<String, Map<String, Integer>> detailPicklistMap = QueryUtil.getPicklistDescriptionApiKeyToValue("orderDetail__c");
            Map<String, Map<Integer, String>> detailLabelMap = QueryUtil.getPicklistDescriptionValueToLabel("orderDetail__c");
            Map<String, Integer> orderStatusOpts = picklistMap.get("orderStatus__c");
            Map<String, Integer> lineStatusOpts = detailPicklistMap.get("lineItemStatus__c");
            Map<Integer, String> lineStatusLabels = detailLabelMap.get("lineItemStatus__c");

            // ====== 逐单构建订单（不写库），失败只记 log ======
            List<MessageCenter__c> notifications = new ArrayList<>();
            List<PendingOrder> toInsertOrder = new ArrayList<>();
            List<PendingOrder> toUpdateOrder = new ArrayList<>();
            int failCount = 0;
            for (Doc doc : docs) {
                try {
                    PendingOrder po = mapper.buildOrder(root, doc, orderMap.get(doc.orderNumber), accountMap,
                            saleOrgMap, quoteMap, orderStatusOpts, shipToMap);
                    if (po.o.getId() != null) {
                        toUpdateOrder.add(po);
                    } else {
                        toInsertOrder.add(po);
                    }
                } catch (Exception e) {
                    failCount++;
                    logger.error(TAG + " 订单构建失败 orderNumber=" + doc.orderNumber + " err=" + e.getMessage(), e);
                }
            }

            // ====== 批量写入订单（先 insert 后 update，分批 200），回填 id ======
            failCount += writer.writeOrders(toInsertOrder, true);
            failCount += writer.writeOrders(toUpdateOrder, false);

            // ====== 源报价单回写（verifier + 状态=4 + relevantOrder__c）======
            // 必须放在订单写入之后：新订单此时才有 id，relevantOrder__c 需要真实订单 id
            failCount += writer.writeBackSourceQuotes(docs, quoteMap.values(), notifications);

            // ====== 特价申请单回写：订单落库拿到 id 后，把订单挂到特价申请单上 ======
            writer.writeBackSpecialOrders(docs);

            // ====== 已有明细：按 orderId 一次 IN 预查询（新订单无已有明细）======
            Set<Long> orderIds = new HashSet<>();
            for (Doc doc : docs) {
                if (doc.orderId != null) {
                    orderIds.add(doc.orderId);
                }
            }
            Map<Long, Map<Integer, ExistingDetail>> existingByOrder = repository.queryExistingDetailsByOrderIds(orderIds);

            // ====== 发运地点：SAP 明细 VSTEL → 发运地点(shippingPoint__c) 名称匹配 → 描述 ======
            // 只预取一次，避免逐行查库
            Map<String, String> shippingPointDescMap = repository.queryShippingPointDescMap(docs);

            // ====== 逐单逐行构建明细（不写库），失败只记 log ======
            List<PendingDetail> toInsertDetail = new ArrayList<>();
            List<PendingDetail> toUpdateDetail = new ArrayList<>();
            Set<String> pendingPosKeys = new HashSet<>();
            for (Doc doc : docs) {
                if (doc.orderId == null || doc.dtl == null) {
                    continue;
                }
                Map<Long, String> priceRestrictions = pricesByOrg == null ? null
                        : pricesByOrg.getOrDefault(saleOrgMap.get(doc.bukrs), Collections.emptyMap());
                Map<Integer, ExistingDetail> existingByPos = existingByOrder.get(doc.orderId);
                if (existingByPos == null) {
                    existingByPos = new HashMap<>();
                    existingByOrder.put(doc.orderId, existingByPos);
                }
                JSONObject existingOrder = orderMap.get(doc.orderNumber);
                logger.info(TAG + " 订单已有明细: orderNumber=" + doc.orderNumber + ", orderId=" + doc.orderId
                        + ", 已有行数=" + existingByPos.size() + ", SAP报文行数=" + doc.dtl.size());
                for (int i = 0; i < doc.dtl.size(); i++) {
                    JSONObject item = doc.dtl.getJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    try {
                        PendingDetail pd = mapper.buildDetail(doc, item, existingByPos, productMap, priceRestrictions, existingOrder,
                                lineStatusOpts, lineStatusLabels, notifications, shipToMap,
                                shippingPointDescMap);
                        if (pd.d.getId() != null) {
                            toUpdateDetail.add(pd);
                        } else {
                            // 同批重复行号只保留第一条，避免重复插入
                            String dedupKey = doc.orderId + "#" + pd.posKey;
                            if (pd.posKey != null && !pendingPosKeys.add(dedupKey)) {
                                logger.warn(TAG + " 同批重复行号，跳过: orderNumber=" + doc.orderNumber + ", 行号=" + pd.posKey);
                                continue;
                            }
                            toInsertDetail.add(pd);
                        }
                    } catch (Exception e) {
                        logger.error(TAG + " 明细构建失败 orderNumber=" + doc.orderNumber + " 行号="
                                + asString(item, "POSICION") + " err=" + e.getMessage(), e);
                    }
                }
            }

            // ====== 批量写入明细（先 insert 后 update，分批 200），回填 id 防重复 ======
            failCount += writer.writeDetails(toInsertDetail, true, existingByOrder);
            failCount += writer.writeDetails(toUpdateDetail, false, existingByOrder);

            try {
                subscriptionNotifications.append(toUpdateDetail, notifications);
            } catch (Exception e) {
                logger.error(TAG + " 汇总订单行订阅通知失败", e);
            }

            // ====== 汇总转单日期变更，和现有消息一起批量写入 ======
            try {
                transferNotifications.append(toInsertOrder, toInsertDetail, toUpdateDetail, quoteMap, notifications);
            } catch (Exception e) {
                logger.error(TAG + " 汇总转单期望发货日期通知失败", e);
            }
            batchInsertNotifications(notifications);

            logger.info(TAG + " 推送完成: total=" + docs.size() + " success=" + (docs.size() - failCount)
                    + " fail=" + failCount);
            return HttpUtil.success(null).toJSONString();

        } catch (Exception e) {
            logger.error(TAG + " 推送销售订单处理异常", e);
            return HttpUtil.success(null).toJSONString();
        }
    }
}
