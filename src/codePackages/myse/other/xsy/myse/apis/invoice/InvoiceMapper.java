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
        // 形式发票号（name 必填，且作 upsert 键）
        inv.setName(invNumber);

        if (hdr != null) {
            // 货币（CURRENCY → currency__c，文本）
            String currency = asString(hdr, "CURRENCY");
            if (currency != null) {
                inv.setCurrency__c(currency);
            }
            // 形式发票日期（DATECREATE → dateCreate__c，yyyy-MM-dd → Long）
            Long dateCreate = parseDate(asString(hdr, "DATECREATE"));
            if (dateCreate != null) {
                inv.setDateCreate__c(dateCreate);
            }
            // 付款条件（PAYERCOND → payerCond__c，选项码）
            String payerCond = asString(hdr, "PAYERCOND");
            if (payerCond != null) {
                Integer code = PAYERCOND_TO_CODE.get(payerCond.trim());
                if (code != null) {
                    inv.setPayerCond__c(code);
                } else {
                    logger.warn("MYSE-16 未匹配付款条件选项: PAYERCOND=" + payerCond + "（CRM 无对应选项，仅日志）");
                }
            }
            // 付款方式（PAYCOND → payCond__c，文本）
            String payCond = asString(hdr, "PAYCOND");
            if (payCond != null) {
                inv.setPayCond__c(payCond);
            }
            // 地址（ADRESS1 → adress1__c，文本）
            String adress1 = asString(hdr, "ADRESS1");
            if (adress1 != null) {
                inv.setAdress1__c(adress1);
            }
            // 电话（TELF1 → telf1__c，文本）
            String telf1 = asString(hdr, "TELF1");
            if (telf1 != null) {
                inv.setTelf1__c(telf1);
            }
            // 含税发票总额（TOT_PAG → tot_Pag__c，Double）
            Double totPag = parseDouble(asString(hdr, "TOT_PAG"));
            if (totPag != null) {
                inv.setTot_Pag__c(totPag);
            }
            // 不含税发票总额（TOTALNET → base_Iva2__c，Double）
            Double totalNet = parseDouble(asString(hdr, "TOTALNET"));
            if (totalNet != null) {
                inv.setBase_Iva2__c(totalNet);
            }
            // 净发票总额（BASE_IVA → base_Iva1__c，Double）
            Double baseIva = parseDouble(asString(hdr, "BASE_IVA"));
            if (baseIva != null) {
                inv.setBase_Iva1__c(baseIva);
            }
            // 未折扣总额（TOT_BTO → tot_Bto__c，Double；SAP 无折扣时可能不发本字段）
            Double totBto = parseDouble(asString(hdr, "TOT_BTO"));
            if (totBto != null) {
                inv.setTot_Bto__c(totBto);
            }
            // 折扣总额（DTO_COMER → dto_Comer__c，Double；SAP 无折扣时可能不发本字段）
            Double dtoComer = parseDouble(asString(hdr, "DTO_COMER"));
            if (dtoComer != null) {
                inv.setDto_Comer__c(dtoComer);
            }
            // 增值税率（PCTJ_IVA → pctj_Iva__c，itemType 33 = 0~1 比例；SAP 发百分比→÷100，如 13.000→0.13）
            Double pctj = parseDouble(asString(hdr, "PCTJ_IVA"));
            if (pctj != null) {
                inv.setPctj_Iva__c(pctj / 100.0);
            }
            // 增值税金额（IMP_IVA → imp_Iva__c，Double）
            Double impIva = parseDouble(asString(hdr, "IMP_IVA"));
            if (impIva != null) {
                inv.setImp_Iva__c(impIva);
            }
            // 发货单关联（DELIVERYNOTEID → deliveryNoteId__c，lookup delivery__c，按 delivery__c 字段反查）
            String deliveryNoteId = asString(hdr, "DELIVERYNOTEID");
            if (deliveryNoteId != null) {
                Long dId = context.repository.resolveByField("delivery__c", "delivery__c", deliveryNoteId, cache);
                if (dId != null) {
                    inv.setDeliveryNoteId__c(dId);
                } else {
                    logger.info("MYSE-16 未找到发货单 delivery__c: delivery__c=" + deliveryNoteId + "（仅日志）");
                }
            }
            //销售组织
            String vkorg=asString(hdr, "VKORG");
            if (vkorg != null) inv.setVkorg__c(context.repository.vkorgIdByNumber(vkorg, cache));

        }

        // 账户关联（E_KUNRG → purchaserId__c，lookup account，按 kunnr__c 反查）
        String kunrg = asString(root, "E_KUNRG");
        if (kunrg != null) {
            Long accId = context.repository.resolveByField("account", "kunnr__c", Integer.parseInt(kunrg)+"", cache);
            if (accId != null) {
                inv.setPurchaserId__c(accId);
            } else {
                logger.info("MYSE-16 未找到账户 account: kunnr__c=" + kunrg + "（仅日志）");
            }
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

                // 名称（必填文本）：明细号 INVNUMBER
                String invNum = asString(item, "INVNUMBER");
                d.setName(invNum != null ? invNum : ("line" + i));

                // 订货号（MATNR → catalogNumber__c，lookup product，按 productCode__c 反查）
                String matNo = asString(item, "MATNR");
                if (matNo != null) {
                    Long productId = context.repository.resolveByField("product", "productCode__c", matNo, cache);
                    if (productId != null) {
                        d.setCatalogNumber__c(productId);
                        resolvedProduct++;
                    } else {
                        logger.warn("MYSE-16 未找到产品 product: productCode__c=" + matNo);
                    }
                }
                // 数量（QUANTITY → quantity__c，整型）
                Double qty = parseDouble(asString(item, "QUANTITY"));
                if (qty != null) {
                    d.setQuantity__c(qty.longValue());
                }
                // 列表价（TOTALIMPORT → totalImport__c，Double）
                Double totalImport = parseDouble(asString(item, "TOTALIMPORT"));
                if (totalImport != null) {
                    d.setTotalImport__c(totalImport);
                }
                // 折扣（DTO → dto__c，Double）
                Double dto = parseDouble(asString(item, "DTO"));
                if (dto != null) {
                    d.setDto__c(dto);
                }
                // 净价（折扣后）（NETIMPORT → netImport__c，Double）
                Double net = parseDouble(asString(item, "NETIMPORT"));
                if (net != null) {
                    d.setNetImport__c(net);
                }
                // 订单关联（ORDERNUMBER → orderNumber__c lookup 反查 + order__c 文本兜底）
                String orderPos = asString(item, "ORDERPOS");

                String orderNo = asString(item, "ORDERNUMBER");
                Long oId = null;
                if (orderNo != null) {
                    d.setOrder__c(orderNo+"/"+orderPos);
                    // 订单号文本（期初数据无订单时先存，后面刷数据回填关联；model.jar 无 setter，用 setAttribute 写）
                    d.setAttribute("orderText__c", orderNo);
                    oId = context.repository.resolveByField("order__c", "orderNumberAutoGenerate__c", orderNo, cache);
                    if (oId != null) {
                        d.setOrderNumber__c(oId);
                        resolvedOrder++;
                    } else {
                        logger.info("MYSE-16 未找到销售订单 order__c: orderNumberAutoGenerate__c=" + orderNo + "（仅存文本 order__c）");
                    }
                }
                // 订单行号文本（同上，先存文本）
                if (orderPos != null) {
                    d.setAttribute("orderLineText__c", orderPos);
                }

                if (orderPos != null) {
                    Long odId = context.repository.resolveOrderPos(orderPos, oId, cache);
                    if (odId != null) {
                        d.setOrderPos__c(odId);
                    } else {
                        logger.info("MYSE-16 未找到订单明细 orderDetail__c(订单id=" + oId + ", 行号=" + orderPos + ")，仅忽略");
                    }
                }
                // 发货单关联（SHIPNUMBER → deliveryNumber__c lookup 反查 + delivery__c 文本兜底）
                String shipNo = asString(item, "SHIPNUMBER");
                if (shipNo != null) {
                    d.setDelivery__c(shipNo+"/"+orderPos);
                    Long dId = context.repository.resolveByField("delivery__c", "delivery__c", shipNo, cache);
                    if (dId != null) {
                        d.setDeliveryNumber__c(dId);
                        resolvedDelivery++;
                    } else {
                        logger.info("MYSE-16 未找到发货单 delivery__c: delivery__c=" + shipNo + "（仅存文本 delivery__c）");
                    }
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
