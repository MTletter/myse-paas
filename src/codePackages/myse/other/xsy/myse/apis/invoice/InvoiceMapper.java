package other.xsy.myse.apis.invoice;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.ProformaInvoice__c;
import com.rkhd.platform.sdk.data.model.ProformaInvoiceDetail__c;
import static other.xsy.myse.utils.JsonValues.getSingleObject;
import static other.xsy.myse.utils.JsonValues.getItems;

import static other.xsy.myse.utils.JsonValues.trimToNull;
import static other.xsy.myse.utils.JsonValues.parseDate;
import static other.xsy.myse.utils.JsonValues.parseDouble;
import static other.xsy.myse.utils.JsonValues.asString;

import java.util.*;

import other.xsy.myse.apis.*;

/** 报文解析与实体构造；保持原接口处理顺序与异常规则。 */
final class InvoiceMapper extends InvoiceSupport {
    private final InvoiceService context;

    InvoiceMapper(InvoiceService context) {
        this.context = context;
    }

    PreparedInvoice prepareInvoice(JSONObject container, RefCache cache) {
        PreparedInvoice prep = new PreparedInvoice();
        JSONObject result = prep.result;
        try {
            // ====== 控制字段 ======
            String actionCode = trimToNull(asString(container, "E_ACTCODE"));
            if (actionCode == null) {
                actionCode = "A";
            }
            actionCode = actionCode.toUpperCase(Locale.ROOT);

            // 发票号：E_DOCNUMBER，作为 name(形式发票号) 的 upsert 键
            String invNumber = trimToNull(asString(container, "E_DOCNUMBER"));
            if (invNumber == null) {
                logger.error("MYSE-16 发票号(E_DOCNUMBER)为空，跳过该单据");
                result.put("action", "skip");
                result.put("error", "发票号(E_DOCNUMBER)不能为空");
                return prep;
            }
            result.put("invNumber", invNumber);

            // 返回信息（ZRES_FAC）
            JSONObject resFac = container.getJSONObject("ZRES_FAC");
            if (resFac != null) {
                logger.info("MYSE-16 ZRES_FAC.RETURNCODE=" + asString(resFac, "RETURNCODE")
                        + ", RETURNMESSAGE=" + asString(resFac, "RETURNMESSAGE"));
            }
            // 货币码（E_WAERS）：proformaInvoice__c 无对应字段，仅日志
            String waers = asString(container, "E_WAERS");
            if (waers != null) {
                logger.info("MYSE-16 E_WAERS=" + waers + "（CRM 无对应字段，仅日志；金额币种见 T_CABS_FAC.CURRENCY）");
            }
            // 公司代码（E_BUKRS）：无对应字段，仅日志
            String bukrs = asString(container, "E_BUKRS");
            if (bukrs != null) {
                logger.info("MYSE-16 E_BUKRS=" + bukrs + "（CRM 无对应字段，仅日志）");
            }

            prep.actionCode = actionCode;
            prep.invNumber = invNumber;

            // ====== D=删除（阶段 C 批量执行）=====
            if ("D".equals(actionCode)) {
                prep.isDelete = true;
                prep.invoiceId = context.repository.findInvoiceIdByName(invNumber, cache);
                return prep;
            }

            // ====== A / C / U = upsert ======
            if (!"A".equals(actionCode) && !"C".equals(actionCode) && !"U".equals(actionCode)) {
                logger.warn("MYSE-16 未知操作码 E_ACTCODE=" + actionCode + "，按 upsert 处理");
            }
            JSONObject hdr = getSingleObject(container, "T_CABS_FAC");
            Long existingId = context.repository.findInvoiceIdByName(invNumber, cache);
            prep.isNew = (existingId == null);
            prep.invoice = buildInvoice(container, hdr, invNumber, cache, existingId);

            JSONArray items = getItems(container, "T_POS_FACMYSEDV");
            prep.details = buildDetails(items, cache);

            result.put("action", "upsert");
            return prep;
        } catch (Exception e) {
            logger.error("MYSE-16 单据解析异常 invNumber=" + result.getString("invNumber")
                    + ": " + e.getMessage(), e);
            result.put("action", "error");
            result.put("error", e.getMessage());
            prep.failed = true;
            return prep;
        }
    }

    ProformaInvoice__c buildInvoice(JSONObject root, JSONObject hdr, String invNumber,
                                           RefCache cache, Long existingId) {
        ProformaInvoice__c inv = new ProformaInvoice__c();
        if (existingId != null) {
            inv.setId(existingId);
        } else {
            inv.setEntityType(PROFORMA_INVOICE_BUSI_TYPE);
        }
        inv.setName(invNumber);

        inv.setCurrency__c(trimToNull(asString(hdr, "CURRENCY")));
        inv.setDateCreate__c(parseDate(asString(hdr, "DATECREATE")));
        String payerCond = trimToNull(asString(hdr, "PAYERCOND"));
        Integer payerCondCode = payerCond == null ? null : PAYERCOND_TO_CODE.get(payerCond);
        inv.setPayerCond__c(payerCondCode);
        if (payerCond != null && payerCondCode == null) {
            logger.warn("MYSE-16 未匹配付款条件选项: PAYERCOND=" + payerCond);
        }
        inv.setPayCond__c(trimToNull(asString(hdr, "PAYCOND")));
        inv.setAdress1__c(trimToNull(asString(hdr, "ADRESS1")));
        inv.setTelf1__c(trimToNull(asString(hdr, "TELF1")));
        inv.setTot_Pag__c(parseDouble(asString(hdr, "TOT_PAG")));
        inv.setBase_Iva2__c(parseDouble(asString(hdr, "TOTALNET")));
        inv.setBase_Iva1__c(parseDouble(asString(hdr, "BASE_IVA")));
        inv.setTot_Bto__c(parseDouble(asString(hdr, "TOT_BTO")));
        inv.setDto_Comer__c(parseDouble(asString(hdr, "DTO_COMER")));
        // PCTJ_IVA 发百分数，CRM 字段存 0~1 的比例。
        Double pctj = parseDouble(asString(hdr, "PCTJ_IVA"));
        inv.setPctj_Iva__c(pctj == null ? null : pctj / 100.0);
        inv.setImp_Iva__c(parseDouble(asString(hdr, "IMP_IVA")));

        String deliveryNote = trimToNull(asString(hdr, "DELIVERYNOTEID"));
        Long deliveryId = context.repository.resolveByField("delivery__c", "delivery__c", deliveryNote, cache);
        inv.setDeliveryNoteId__c(deliveryId);
        if (deliveryNote != null && deliveryId == null) {
            logger.info("MYSE-16 未找到发货单 delivery__c: delivery__c=" + deliveryNote);
        }
        String vkorg = trimToNull(asString(hdr, "VKORG"));
        inv.setVkorg__c(vkorg == null ? null : context.repository.vkorgIdByNumber(vkorg, cache));

        String kunrg = trimToNull(asString(root, "E_KUNRG"));
        String accountCode = kunrg == null ? null : String.valueOf(Integer.parseInt(kunrg));
        Long accountId = context.repository.resolveByField("account", "kunnr__c", accountCode, cache);
        inv.setPurchaserId__c(accountId);
        if (kunrg != null && accountId == null) {
            logger.info("MYSE-16 未找到账户 account: kunnr__c=" + kunrg);
        }

        // 落库由阶段 C 的批量方法统一执行（batchUpsertMain）
        return inv;
    }

    List<ProformaInvoiceDetail__c> buildDetails(JSONArray items, RefCache cache) {
        List<ProformaInvoiceDetail__c> details = new ArrayList<>();
        int resolvedProduct = 0;
        int resolvedOrder = 0;
        int resolvedDelivery = 0;
        if (items != null) {
            for (int i = 0; i < items.size(); i++) {
                JSONObject item = items.getJSONObject(i);
                if (item == null) {
                    continue;
                }
                ProformaInvoiceDetail__c d = new ProformaInvoiceDetail__c();
                d.setEntityType(PROFORMA_INVOICE_DETAIL_BUSI_TYPE);
                // proformaInvoiceId__c 在阶段 C 批量落库前统一回填

                // 名称为 CRM 必填，保留没有 SAP 明细号时的占位。
                String invNum = trimToNull(asString(item, "INVNUMBER"));
                d.setName(invNum != null ? invNum : "line" + i);

                String matNo = trimToNull(asString(item, "MATNR"));
                Long productId = context.repository.resolveByField("product", "productCode__c", matNo, cache);
                d.setCatalogNumber__c(productId);
                if (productId != null) {
                    resolvedProduct++;
                } else if (matNo != null) {
                    logger.warn("MYSE-16 未找到产品 product: productCode__c=" + matNo);
                }
                Double qty = parseDouble(asString(item, "QUANTITY"));
                d.setQuantity__c(qty == null ? null : qty.longValue());
                d.setTotalImport__c(parseDouble(asString(item, "TOTALIMPORT")));
                d.setDto__c(parseDouble(asString(item, "DTO")));
                d.setNetImport__c(parseDouble(asString(item, "NETIMPORT")));

                // 订单和发货单引用未匹配时，保留 SAP 单号、行号文本。
                String orderPos = trimToNull(asString(item, "ORDERPOS"));
                String orderNo = trimToNull(asString(item, "ORDERNUMBER"));
                String positionSuffix = orderPos == null ? "" : "/" + orderPos;
                d.setOrder__c(orderNo == null ? null : orderNo + positionSuffix);
                d.setAttribute("orderText__c", orderNo);
                d.setAttribute("orderLineText__c", orderPos);
                Long orderId = context.repository.resolveByField("order__c", "orderNumberAutoGenerate__c", orderNo, cache);
                d.setOrderNumber__c(orderId);
                if (orderId != null) {
                    resolvedOrder++;
                } else if (orderNo != null) {
                    logger.info("MYSE-16 未找到销售订单 order__c: orderNumberAutoGenerate__c=" + orderNo + "（仅存文本）");
                }
                Long orderPosId = context.repository.resolveOrderPos(orderPos, orderId, cache);
                d.setOrderPos__c(orderPosId);
                if (orderPos != null && orderPosId == null) {
                    logger.info("MYSE-16 未找到订单明细 orderDetail__c(订单id=" + orderId + ", 行号=" + orderPos + ")");
                }

                String shipNo = trimToNull(asString(item, "SHIPNUMBER"));
                d.setDelivery__c(shipNo == null ? null : shipNo + positionSuffix);
                Long deliveryId = context.repository.resolveByField("delivery__c", "delivery__c", shipNo, cache);
                d.setDeliveryNumber__c(deliveryId);
                if (deliveryId != null) {
                    resolvedDelivery++;
                } else if (shipNo != null) {
                    logger.info("MYSE-16 未找到发货单 delivery__c: delivery__c=" + shipNo + "（仅存文本）");
                }

                details.add(d);
            }
        }
        logger.info("MYSE-16 形式发票明细构造完成: 条数=" + details.size()
                + ", 解析产品=" + resolvedProduct + ", 解析订单=" + resolvedOrder
                + ", 解析发货单=" + resolvedDelivery);
        return details;
    }
}
