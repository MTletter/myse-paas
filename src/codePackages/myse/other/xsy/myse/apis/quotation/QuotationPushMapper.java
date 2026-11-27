package other.xsy.myse.apis.quotation;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.QuoteDetail__c;
import com.rkhd.platform.sdk.data.model.Quote__c;
import org.apache.commons.lang.StringUtils;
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

            q.setCreatorOne__c(creator);
        }

        if (existing != null && StringUtils.isBlank(existing.getString("creatorOne__c"))) {
            q.setCreatorOne__c(creator);
        }

        q.setQuoteNumberAutoGenerate__c(doc.orderNumber);

        //创建日期
        Long creationDate = parseDateTime(hdr.getString("CREATIONTIME"));
        if (creationDate != null) {
            q.setCreatedAt__c(creationDate);
        }

        // 账户：按 SAP 客户号 kunnr__c 反查 account.id
        String purchaser = trimToNull(hdr.getString("PURCHASERID"));
        if (purchaser != null) {
            Long accountId = accountMap.get(Long.parseLong(purchaser)+"");
            if (accountId != null) {
                q.setPurchaserId__c(accountId);
            } else {
                logger.warn(TAG + " 未找到账户 account: kunnr__c=" + purchaser);
            }
        }

        // 销售组织：SAP E_BUKRS（根节点）→ 按 companyCode__c 反查 saleorg__c.id
        if (doc.bukrs != null) {
            Long saleOrgId = saleOrgMap.get(doc.bukrs);
            if (saleOrgId != null) {
                q.setSalesOrganization__c(saleOrgId);
            } else {
                logger.warn(TAG + " 未找到销售组织 saleorg__c: companyCode__c=" + doc.bukrs);
            }
        }

        String cuPo = trimToNull(hdr.getString("PURCHASEORDER"));
        String pmsFlag=trimToNull(hdr.getString("BSTZD"));
        if (pmsFlag != null) {
            q.setPmsFlag__c(pmsFlag);
        }
        if (cuPo != null) {
            if("ESPA".equals(pmsFlag)) {
                q.setPmsId__c(cuPo);
                // 特价申请单：记录标志 + 特价申请单号，落库后回写特价申请单关联
                doc.pmsFlag = pmsFlag;
                doc.pmsId = cuPo;
            } else{
                q.setPurchaseOrder__c(cuPo);
            }
        }

        // 报价单状态：SAP ORDERSTATUS（字母 apiKey，如 O/C/P）→ quoteStatus__c 选项码
        // 与库里现有状态不同时写回，并在保存成功后发消息中心通知
        PendingQuote pq = new PendingQuote();
        pq.q = q;
        pq.doc = doc;
        String orderStatus = trimToNull(hdr.getString("ORDERSTATUS"));
        if (orderStatus != null) {
            // 库里旧状态：XOQL 可能返回整数 / 中文 label 数组 / apiKey，统一换算成选项 value
            Integer oldStatus = extractStatusValue(existing == null ? null : existing.get("quoteStatus__c"), statusOpts, statusLabels);
            // 2026-10-21 老板口径：更新场景下，若销售易里该报价单已是【全部拒单】，
            //   则不再接收 SAP 下发的状态（保留原状态，也不发状态变更通知）。
            //   仅对更新生效；新建时库里没有旧状态，不受此限制。
            if (isUpdate && isRejectedStatus(oldStatus, statusOpts, statusLabels)) {
                logger.info(TAG + " 该报价单已是【全部拒单】，忽略 SAP 下发的状态: orderNumber="
                        + doc.orderNumber + ", 库里状态=" + (statusLabels == null ? oldStatus : statusLabels.get(oldStatus))
                        + ", SAP ORDERSTATUS=" + orderStatus);
            } else {
                Integer newStatus = statusOpts == null ? null : statusOpts.get(orderStatus);
                if (newStatus == null) {
                    logger.warn(TAG + " 未识别报价单状态 ORDERSTATUS=" + orderStatus + "（quoteStatus__c 不赋值、不发通知）");
                } else {
                    q.setQuoteStatus__c(newStatus);
                    pq.oldStatus = oldStatus;
                    pq.newStatus = newStatus;
                    if (statusLabels != null) {
                        pq.newStatusLabel = statusLabels.get(newStatus);
                        pq.oldStatusLabel = statusLabels.get(oldStatus);
                    }
                }
            }
        }
        Double total = parseDouble(hdr.getString("TOTALPRICE"));
        if (total != null) {
            q.setTotalPrice__c(total);
        }
        Double totalWith = parseDouble(hdr.getString("TOTALAMOUNTWITHSURCHARGE"));
        if (totalWith != null) {
            q.setTotalAmount__c(totalWith);
        }
        String ship = buildAddress(hdr);
        if (ship != null && !ship.isEmpty()) {
            q.setShipToAddress__c(ship);
        }

        Long statusDate = parseDate(hdr.getString("QOTDATE"));
        if (statusDate != null) {
            q.setStatusDate__c(statusDate);
            q.setTransferOrderDate__c(statusDate);
        }
        // 项目名称：PROJECTNAME → projectName__c（文本，直接写）
        String projectName = trimToNull(hdr.getString("PROJECTNAME"));
        if (projectName != null) {
            q.setProjectName__c(projectName);
        }

        if (doc.returnMsg != null) {
            q.setSyncDescription__c(doc.returnMsg);
        }
        // 通知接收方：账户取本次落库的 purchaserId__c（没有则取库里旧值），负责人取库里已有负责人
        pq.notifyAccountId = q.getPurchaserId__c() != null ? q.getPurchaserId__c()
                : (existing == null ? null : existing.getLong("purchaserId__c"));
        pq.notifyOwnerId = (existing == null ? null : existing.getLong("ownerId"));
        return pq;
    }

    PendingDetail buildDetail(Doc doc, JSONObject item, Map<String, ExistingDetail> existingByPos,
                                      Map<String, Long> productMap) {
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
        if (pos != null) {
            d.setPosicion__c(pos);
        }
        // 产品：订货号(CATALOGNUMBER) → product.productCode__c 反查 id
        String matNo = trimToNull(item.getString("CATALOGNUMBER"));
        if (matNo != null) {
            Long productId = productMap.get(matNo);
            if (productId != null) {
                d.setCatalogNumber__c(productId);
            } else {
                logger.warn(TAG + " 未找到产品 product: productCode__c=" + matNo);
            }
        }

        //订单直降
        Double QUARTYBONUSDIS = parseDouble(item.getString("QUARTYBONUSDIS"));
        if (QUARTYBONUSDIS != null) {
            d.setDisCountk03b__c(QUARTYBONUSDIS);
        }
        Double qty = parseDouble(item.getString("QUANTITY"));
        if (qty != null) {
            d.setQuantity__c(qty.longValue());
        }
        // 列表价(含税)：PROFILEPRICE → unitnetPrice__c
        Double profilePrice = parseDouble(item.getString("PROFILEPRICE"));
        if (profilePrice != null) {
            d.setUnitnetPrice__c(profilePrice);
        }
        // 折扣后单价(含税)：UNITNETPRICE → profilePrice__c
        Double listPrice = parseDouble(item.getString("UNITNETPRICE"));
        if (listPrice != null) {
            d.setProfilePrice__c(listPrice);
        }
        Double ext = parseDouble(item.getString("EXTENDEDPROFILEPRICE"));
        if (ext != null) {
            d.setExtendedProfilePrice__c(ext);
        }

        String discPct = trimToNull(item.getString("DISCOUNTPERCENTAGE"));
        if (StringUtils.isNotBlank(discPct)) {
            if ("ESPA".equals(doc.pmsFlag)) {
                d.setDisCountPercentage__c(parseDouble(discPct));
            } else {
                d.setDisCountPercentage__c(parseDouble(discPct));
            }
        }
        String discK03c = trimToNull(item.getString("DISCOUNTK03A"));
        if (StringUtils.isNotBlank(discK03c)) {
            d.setDisCountk03c__c(parseDouble(discK03c));
        }
        // 销售单位：SAP 单位码 → CRM 选项码（itemType 3 整型）
        String salesUnit = trimToNull(item.getString("SALES_UNIT"));
        if (salesUnit != null) {
            Integer unitCode = mapSalesUnit(salesUnit);
            if (unitCode != null) {
                d.setSalesUnit__c(unitCode);
            } else {
                logger.warn(TAG + " 未识别销售单位 SALES_UNIT=" + salesUnit + "，跳过");
            }
        }
        // 期望交货日期：REQUIREDELIVERYDATE → requestedDeliveryDate__c（原误用 COMMITTEDDATE/EDATU）
        // 变更检测：仅当该行已存在且库里原日期非空、且与本次 SAP 日期不同时，
        // 把库里原日期备份到 requestedDeliveryDateOld__c 并通知；未变更则不动该字段。
        Long rdd = parseDate(item.getString("REQUIREDELIVERYDATE"));
        pd.rdd = rdd;
        if (rdd != null) {
            Long oldDate = existing != null ? existing.requestedDeliveryDate : null;
            if (oldDate != null && !oldDate.equals(rdd)) {
                d.setRequestedDeliveryDateOld__c(oldDate);
                pd.dateChanged = true;
                logger.info(TAG + " 明细行期望发货日期变更: quoteNumber=" + doc.orderNumber + ", 行号=" + pos
                        + ", " + formatDate(oldDate) + " → " + formatDate(rdd));
            }
            // 库里原日期为空（首次下发）时无"旧日期"可备份，不视为变更、不通知
            d.setRequestedDeliveryDate__c(rdd);
        }
        // 预计交货日期：PROMISEDATE → promiseDate__c
        Long pd2 = parseDate(item.getString("PROMISEDATE"));
        if (pd2 != null) {
            d.setPromiseDate__c(pd2);
        }
        // 产品标准交货期（工作日）：LEADTIME → leadTime__c（itemType 6 实数，原值写入）
        Double leadTime = parseDouble(item.getString("LEADTIME"));
        if (leadTime != null) {
            d.setLeadTime__c(leadTime);
        }
        String ship = buildAddress(item);
        if (ship != null && !ship.isEmpty()) {
            d.setShipToAddress__c(ship);
        }
        return pd;
    }
}
