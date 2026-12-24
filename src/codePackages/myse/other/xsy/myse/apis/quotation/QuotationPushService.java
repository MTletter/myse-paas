package other.xsy.myse.apis.quotation;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.MessageCenter__c;
import other.xsy.myse.utils.HttpUtil;
import static other.xsy.myse.utils.JsonValues.getSingleObject;
import other.xsy.myse.utils.QueryUtil;

import java.util.*;

import other.xsy.myse.apis.*;

/** 请求处理阶段编排；保持原接口处理顺序与异常规则。 */
public class QuotationPushService extends QuotationPushSupport {
    final QuotationPushRepository repository = new QuotationPushRepository(this);
    final QuotationPushMapper mapper = new QuotationPushMapper(this);
    final QuotationPushWriter writer = new QuotationPushWriter(this);

    public String execute(String body) {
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
            boolean wrapped = outputItems != null && !outputItems.isEmpty();
            if (wrapped) {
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

            // ====== 拆分成单条报价单（每个容器独立解析控制字段与明细）======
            List<Doc> docs = new ArrayList<>();
            for (JSONObject container : containers) {
                // 控制字段：容器级（老格式即根级，新格式为 T_OUTPUT.item 元素级）
                String cAction = trimToNull(container.getString("E_ACTCODE"));
                if (cAction == null) {
                    cAction = "U";
                }
                cAction = cAction.toUpperCase(Locale.ROOT);
                if (!"A".equals(cAction) && !"C".equals(cAction) && !"U".equals(cAction)
                        && !"D".equals(cAction)) {
                    logger.warn(TAG + " 未知操作码 E_ACTCODE=" + cAction + "，按 upsert 处理");
                }

                // T_ZORDER_HDR.item 兼容 单对象（历史报文）/ 数组（批量推送）
                JSONArray hdrs = getItems(container, "T_ZORDER_HDR");
                if (hdrs == null || hdrs.isEmpty()) {
                    logger.warn(TAG + " T_ZORDER_HDR 为空，忽略");
                    continue;
                }
                boolean batchMode = hdrs.size() > 1;
                if (batchMode) {
                    logger.info(TAG + " 入参(批量): 条数=" + hdrs.size());
                } else {
                    logger.info(TAG + " 入参(单条): " + other.xsy.myse.utils.ApiLog.summary(container));
                    logger.debug(TAG + " 入参(单条): " + container.toJSONString());
                }

                // 容器级共用控制字段（单条场景）
                JSONArray rootDtl = getItems(container, "T_ZORDER_DTL");
                String rootBukrs = trimToNull(container.getString("E_BUKRS"));
                JSONObject resOrders = container.getJSONObject("E_RES_ORDERS_LINE");
                String rootReturnMsg = resOrders != null ? trimToNull(resOrders.getString("RETURNMESSAGE")) : null;
                JSONObject rootQon = getSingleObject(container, "T_ZQUOTATION_ORDER_NUMBER");
                String rootSapQuotationOrderNo = rootQon != null ? trimToNull(rootQon.getString("ORDER_NUMBER")) : null;

                for (int i = 0; i < hdrs.size(); i++) {
                    JSONObject hdr = hdrs.getJSONObject(i);
                    if (hdr == null) {
                        logger.warn(TAG + " T_ZORDER_HDR 第 " + i + " 条为空，跳过");
                        continue;
                    }
                    String orderNumber = trimToNull(hdr.getString("ORDERNUMBER"));
                    if (orderNumber == null) {
                        orderNumber = trimToNull(container.getString("E_DOCNUMBER"));
                    }
                    if (orderNumber == null) {
                        logger.error(TAG + " 第 " + i + " 条报价单缺少报价单号(ORDERNUMBER/E_DOCNUMBER)，跳过");
                        continue;
                    }
                    Doc doc = new Doc();
                    doc.hdr = hdr;
                    doc.orderNumber = orderNumber;
                    doc.actionCode = cAction;
                    String bukrs = trimToNull(hdr.getString("E_BUKRS"));
                    doc.bukrs = bukrs != null ? bukrs : rootBukrs;
                    JSONObject r = hdr.getJSONObject("E_RES_ORDERS_LINE");
                    doc.returnMsg = r != null ? trimToNull(r.getString("RETURNMESSAGE")) : rootReturnMsg;
                    JSONObject qon = getSingleObject(hdr, "T_ZQUOTATION_ORDER_NUMBER");
                    doc.sapQuotationOrderNo = qon != null ? trimToNull(qon.getString("ORDER_NUMBER"))
                            : (batchMode ? null : rootSapQuotationOrderNo);
                    // 明细：优先取 HDR item 内联的 T_ZORDER_DTL；否则取容器级 T_ZORDER_DTL
                    //      （新批量格式的 T_ZORDER_DTL 就在容器级，单条历史报文也在根级）
                    JSONArray dtl = getItems(hdr, "T_ZORDER_DTL");
                    if (dtl == null) {
                        if (batchMode) {
                            logger.warn(TAG + " 批量模式第 " + i + " 条报价单无内联 T_ZORDER_DTL，明细视为空: quoteNumber=" + orderNumber);
                        } else {
                            dtl = rootDtl;
                        }
                    }
                    doc.dtl = dtl;
                    docs.add(doc);
                }
            }
            if (docs.isEmpty()) {
                logger.warn(TAG + " 无有效报价单，忽略");
                return HttpUtil.success(null).toJSONString();
            }

            // ====== D=删除（当前仅记日志，不做实际删除）======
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
                logger.info(TAG + " 删除操作（当前未执行删除）: quoteNumber=" + doc.orderNumber);
            }
            if (upsertDocs.isEmpty()) {
                return HttpUtil.success(null).toJSONString();
            }
            docs = upsertDocs;

            // ====== 预收集业务键 ======
            Set<String> quoteNumbers = new HashSet<>();
            Set<String> kunnrs = new HashSet<>();
            Set<String> bukrsSet = new HashSet<>();
            Set<String> sapOrderNos = new HashSet<>();
            Set<String> matNos = new HashSet<>();
            for (Doc doc : docs) {
                quoteNumbers.add(doc.orderNumber);
                if (doc.bukrs != null) {
                    bukrsSet.add(doc.bukrs);
                }
                if (doc.sapQuotationOrderNo != null) {
                    sapOrderNos.add(doc.sapQuotationOrderNo);
                }
                String purchaser = trimToNull(doc.hdr.getString("PURCHASERID"));
                if (purchaser == null) {
                    purchaser = trimToNull(doc.hdr.getString("CUSTOMERID"));
                }
                if (purchaser != null) {
                    kunnrs.add(Long.parseLong(purchaser)+"");
                }
                if (doc.dtl != null) {
                    for (int i = 0; i < doc.dtl.size(); i++) {
                        JSONObject item = doc.dtl.getJSONObject(i);
                        if (item == null) {
                            continue;
                        }
                        String matNo = trimToNull(item.getString("CATALOGNUMBER"));
                        if (matNo != null) {
                            matNos.add(matNo);
                        }
                    }
                }
            }

            // ====== 一次 IN 批量预查询（循环内零反查 SQL）======
            Map<String, JSONObject> quoteMap = queryQuotesByNumbers(quoteNumbers);
            Map<String, Long> accountMap = queryIdsByFieldIn("account", "kunnr__c", kunnrs);
            Map<String, Long> saleOrgMap = queryIdsByFieldIn("saleorg__c", "companyCode__c", bukrsSet);
            Map<String, Long> orderMap = queryIdsByFieldIn("order__c", "orderNumberAutoGenerate__c", sapOrderNos);
            Map<String, Long> productMap = queryIdsByFieldIn("product", "productCode__c", matNos);
            Map<Long, Map<Long, String>> pricesByOrg = queryPriceRestrictions(productMap.values(), saleOrgMap.values());

            // 报价单状态选项集：整请求只取一次
            Map<String, Map<String, Integer>> quoteStatusMap = QueryUtil.getPicklistDescriptionApiKeyToValue("quote__c");
            Map<String, Map<Integer, String>> quoteLabelMap = QueryUtil.getPicklistDescriptionValueToLabel("quote__c");
            Map<String, Integer> statusOpts  = quoteStatusMap.get("quoteStatus__c");
            Map<Integer, String> statusLabels =quoteLabelMap.get("quoteStatus__c");

            // ====== 逐单构建报价单（不写库），失败只记 log ======
            List<MessageCenter__c> notifications = new ArrayList<>();
            List<PendingQuote> toInsertQuote = new ArrayList<>();
            List<PendingQuote> toUpdateQuote = new ArrayList<>();
            int failCount = 0;
            for (Doc doc : docs) {
                try {
                    PendingQuote pq = mapper.buildQuote(doc, quoteMap.get(doc.orderNumber), accountMap, saleOrgMap,
                            orderMap, statusOpts, statusLabels);
                    if (pq.q.getId() != null) {
                        toUpdateQuote.add(pq);
                    } else {
                        toInsertQuote.add(pq);
                    }
                } catch (Exception e) {
                    failCount++;
                    logger.error(TAG + " 报价单构建失败 quoteNumber=" + doc.orderNumber + " err=" + e.getMessage(), e);
                }
            }

            // ====== 批量写入报价单（先 insert 后 update，分批 200），回填 id ======
            failCount += writer.writeQuotes(toInsertQuote, true, notifications);
            failCount += writer.writeQuotes(toUpdateQuote, false, notifications);

            // ====== 特价申请单回写：报价单落库拿到 id 后，把报价单挂到特价申请单上 ======
            writer.writeBackSpecialOrders(docs);

            // ====== 已有明细：按 quoteId 一次 IN 预查询（新报价单无已有明细）======
            Set<Long> quoteIds = new HashSet<>();
            for (Doc doc : docs) {
                if (doc.quoteId != null) {
                    quoteIds.add(doc.quoteId);
                }
            }
            Map<Long, Map<String, ExistingDetail>> existingByQuote = repository.queryExistingDetailsByQuoteIds(quoteIds);

            // ====== 逐单逐行构建明细（不写库），失败只记 log ======
            List<PendingDetail> toInsertDetail = new ArrayList<>();
            List<PendingDetail> toUpdateDetail = new ArrayList<>();
            Set<String> pendingPosKeys = new HashSet<>();
            for (Doc doc : docs) {
                if (doc.quoteId == null || doc.dtl == null) {
                    continue;
                }
                Map<Long, String> priceRestrictions = pricesByOrg == null ? null
                        : pricesByOrg.getOrDefault(saleOrgMap.get(doc.bukrs), Collections.emptyMap());
                Map<String, ExistingDetail> existingByPos = existingByQuote.get(doc.quoteId);
                if (existingByPos == null) {
                    existingByPos = new HashMap<>();
                    existingByQuote.put(doc.quoteId, existingByPos);
                }
                logger.info(TAG + " 报价单已有明细: quoteNumber=" + doc.orderNumber + ", quoteId=" + doc.quoteId
                        + ", 已有行数=" + existingByPos.size() + ", SAP报文行数=" + doc.dtl.size());
                for (int i = 0; i < doc.dtl.size(); i++) {
                    JSONObject item = doc.dtl.getJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    try {
                        PendingDetail pd = mapper.buildDetail(doc, item, existingByPos, productMap, priceRestrictions);
                        if (pd.d.getId() != null) {
                            toUpdateDetail.add(pd);
                        } else {
                            // 同批重复行号（归一化后）只保留第一条，避免重复插入
                            String dedupKey = doc.quoteId + "#" + pd.posKey;
                            if (pd.posKey != null && !pendingPosKeys.add(dedupKey)) {
                                logger.warn(TAG + " 同批重复行号，跳过: quoteNumber=" + doc.orderNumber + ", 行号=" + pd.posKey);
                                continue;
                            }
                            toInsertDetail.add(pd);
                        }
                    } catch (Exception e) {
                        logger.error(TAG + " 明细构建失败 quoteNumber=" + doc.orderNumber + " 行号="
                                + item.getString("POSICION") + " err=" + e.getMessage(), e);
                    }
                }
            }

            // ====== 批量写入明细（先 insert 后 update，分批 200），回填 id 防重复 ======
            failCount += writer.writeDetails(toInsertDetail, true, existingByQuote);
            failCount += writer.writeDetails(toUpdateDetail, false, existingByQuote);

            batchInsertNotifications(notifications);

            logger.info(TAG + " 推送完成: total=" + docs.size() + " success=" + (docs.size() - failCount)
                    + " fail=" + failCount);
            return HttpUtil.success(null).toJSONString();

        } catch (Exception e) {
            logger.error(TAG + " 推送报价单处理异常", e);
            return HttpUtil.success(null).toJSONString();
        }
    }
}
