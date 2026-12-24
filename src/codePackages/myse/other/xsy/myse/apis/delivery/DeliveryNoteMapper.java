package other.xsy.myse.apis.delivery;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.Delivery__c;
import com.rkhd.platform.sdk.data.model.DeliveryDetail__c;
import com.rkhd.platform.sdk.data.model.PackingDetail__c;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.model.XObject;
import other.xsy.myse.utils.JsonValues;
import static other.xsy.myse.utils.JsonValues.getItems;

import other.xsy.myse.apis.delivery.DeliveryNoteData.RefCache;
import other.xsy.myse.apis.delivery.DeliveryNoteData.PreparedDelivery;
import other.xsy.myse.apis.delivery.DeliveryNoteData.DeliveryLine;

/** SAP 报文解析和字段映射；仅构造实体及处理结果，不写库。 */
public final class DeliveryNoteMapper {
    private static final Logger logger = LoggerFactory.getLogger();
    private final DeliveryNoteRepository repository;

    public DeliveryNoteMapper(DeliveryNoteRepository repository) {
        this.repository = repository;
    }

    private static final String[][] HEADER_TEXT = {
            {"NAME1", "name1__c"}, {"STREET", "street__c"},
            {"PHONE", "phone__c"}, {"FAX", "fax__c"},
            {"CARRIER", "travelNumber__c"},{"TRACN", "tracn__c"}, {"UNIT", "unit__c"}, {"UNITV", "unitv__c"},
            {"VENDORCARRIER", "vendorCarrier__c"}, {"PHONEVENDOR", "phoneVendor__c"},
            {"CITY", "city__c"},
    };
    /** 表头/行 日期字段（parseDate）：{ SAP字段 → CRM字段 } */
    private static final String[][] HEADER_DATE = {
            {"KODAT", "kodat__c"}, {"WADAT", "wadat__c"}, {"PACKDATE", "packDate__c"},
    };

    public PreparedDelivery prepareDelivery(JSONObject container,
                                            RefCache cache, Map<String, Map<String, Integer>> deliveryPicklistMap) {
        PreparedDelivery prep = new PreparedDelivery();
        JSONObject result = prep.result;
        try {
            // ====== 控制字段 ======
            String actionCode = JsonValues.trimToNull(JsonValues.asString(container, "E_ACTCODE"));
            if (actionCode == null) {
                actionCode = "A";
            }
            actionCode = actionCode.toUpperCase(Locale.ROOT);

            // 交货单号（DN 号）：E_DOCNUMBER，作为 delivery__c(发货单号字段) 的 upsert 键
            String dnNumber = JsonValues.trimToNull(JsonValues.asString(container, "E_DOCNUMBER"));
            if (dnNumber == null) {
                logger.error("MYSE-17 交货单号(E_DOCNUMBER)为空，跳过该单据");
                result.put("action", "skip");
                result.put("error", "交货单号(E_DOCNUMBER)不能为空");
                return prep;
            }
            result.put("dnNumber", dnNumber);

            // 返回信息（E_RES_ORDERS_LINE）
            JSONObject resLine = container.getJSONObject("E_RES_ORDERS_LINE");
            if (resLine != null) {
                logger.info("MYSE-17 E_RES_ORDERS_LINE.RETURNCODE=" + JsonValues.asString(resLine, "RETURNCODE"));
            }
            // 货币码（E_WAERS）：delivery__c 无对应字段，仅日志
            String waers = JsonValues.asString(container, "E_WAERS");
            if (waers != null) {
                logger.info("MYSE-17 E_WAERS=" + waers + "（CRM 无对应字段，仅日志）");
            }

            prep.actionCode = actionCode;
            prep.dnNumber = dnNumber;

            // ====== D=删除（阶段 C 批量执行）=====
            if ("D".equals(actionCode)) {
                prep.isDelete = true;
                prep.deliveryId = repository.findDeliveryIdByNumber(dnNumber, cache);
                return prep;
            }

            // ====== A / C / U = upsert ======
            if (!"A".equals(actionCode) && !"C".equals(actionCode) && !"U".equals(actionCode)) {
                logger.warn("MYSE-17 未知操作码 E_ACTCODE=" + actionCode + "，按 upsert 处理");
            }
            Long existingId = repository.findDeliveryIdByNumber(dnNumber, cache);
            prep.isNew = (existingId == null);
            prep.delivery = buildDelivery(container, dnNumber, cache, existingId, deliveryPicklistMap);

            JSONArray lines = getItems(container, "T_DELIVERY_LINE");
            JSONArray packs = getItems(container, "T_PACKINGLIST");
            prep.lines = buildDeliveryDetails(lines, cache);
            prep.packs = buildPackingDetails(dnNumber, packs, cache, prep.packPositions);

            result.put("action", "upsert");
            return prep;
        } catch (Exception e) {
            logger.error("MYSE-17 单据解析异常 dnNumber=" + result.getString("dnNumber")
                    + ": " + e.getMessage(), e);
            result.put("action", "error");
            result.put("error", e.getMessage());
            prep.failed = true;
            return prep;
        }
    }

    private Delivery__c buildDelivery(JSONObject root, String dnNumber,
                                      RefCache cache, Long existingId,
                                      Map<String, Map<String, Integer>> deliveryMap) {
        Delivery__c d = new Delivery__c();
        if (existingId != null) {
            d.setId(existingId);
        } else {
            d.setEntityType(DeliveryNoteBusinessTypes.DELIVERY);
        }
        d.setName(dnNumber);
        d.setDelivery__c(dnNumber);

        JSONObject hdr = root.getJSONObject("T_DELIVERY_HDR");
        // 日期字段优先取 HDR；HDR 无则回退首个发货行
        JSONArray linesForDate = getItems(root, "T_DELIVERY_LINE");
        JSONObject dateSrc = (hdr != null) ? hdr
                : ((linesForDate != null && linesForDate.size() > 0) ? linesForDate.getJSONObject(0) : null);

        for (String[] field : HEADER_TEXT) {
            setStr(d, field[1], JsonValues.asString(hdr, field[0]));
        }
        // 发运地点：SHIPPT 代码 → shippingCode__c；按代码匹配 shippingPoint__c 对象 → shippingPoint__c 存描述（未匹配保留原值）
        String shipt = JsonValues.trimToNull(JsonValues.asString(hdr, "SHIPPT"));
        setStr(d, "shippingCode__c", shipt);
        if (shipt != null) {
            String shipDesc = cache == null ? null : cache.shippingPointByCode.get(shipt.toUpperCase(Locale.ROOT));
            setStr(d, "shippingPoint__c", shipDesc == null ? shipt : shipDesc);
            if (shipDesc == null) {
                logger.warn("MYSE-17 发运地点未匹配 shippingPoint__c，保留 SAP 原值: SHIPT=" + shipt);
            }
        }
        d.setWeight__c(JsonValues.parseDouble(JsonValues.asString(hdr, "WEIGHT")));
        d.setVol__c(JsonValues.parseDouble(JsonValues.asString(hdr, "VOL")));
        // 旧报文仅有 NAME3 时兼容。NAME2 显式为空时按 SAP 清空。
        String nameField = hdr != null && hdr.containsKey("NAME2") ? "NAME2" : "NAME3";
        setStr(d, "name2__c", JsonValues.asString(hdr, nameField));
        d.setShipToAddress__c(JsonValues.trimToNull(JsonValues.asString(hdr, "STREET")));
        String status = JsonValues.trimToNull(JsonValues.asString(hdr, "STATUS"));
        d.setDeliveryStatus__c(status == null ? null : ("A".equals(status) ? 1 : 2));

        String kunnr = JsonValues.trimToNull(JsonValues.asString(hdr, "KUNNR"));
        Long accountId = repository.findAccountIdByKunnr(kunnr, cache);
        d.setPurchaseId__c(accountId);
        if (kunnr != null && accountId == null) {
            logger.warn("MYSE-17 未找到账户 account: kunnr__c=" + kunnr);
        }
        String vkorg = JsonValues.trimToNull(JsonValues.asString(hdr, "VKORG"));
        d.setVkorg__c(vkorg == null ? null : repository.vkorgIdByNumber(vkorg, cache));

        String cmgst = JsonValues.trimToNull(JsonValues.asString(hdr, "CMGST"));
        Map<String, Integer> cmgstOptions = deliveryMap == null ? null : deliveryMap.get("cmgst__c");
        Integer cmgstCode = cmgst == null || cmgstOptions == null ? null : cmgstOptions.get(cmgst);
        d.setCmgst__c(cmgstCode);
        if (cmgst != null && cmgstCode == null) {
            logger.warn("MYSE-17 信用状态未匹配 CMGST=" + cmgst);
        }
        String region = JsonValues.trimToNull(JsonValues.asString(hdr, "REGION"));
        String provinceName = region == null ? null : repository.findProvinceNameByCode(region, cache);
        d.setRegion__c(provinceName);
        if (region != null && provinceName == null) {
            logger.warn("MYSE-17 未匹配到省份 region__c: provinceCode__c=" + region);
        }
        setStr(d, "createdAt__c", mergeDateTime(hdr));

        // 日期字段（优先 HDR，回退首个发货行）
        mapDateFields(d, dateSrc, HEADER_DATE);
        // 发货单创建时间（E_TIMESTAMP 文本，取根级）
        setStr(d, "e_timeStamp__c", JsonValues.asString(root, "E_TIMESTAMP"));
        return d;
    }

    private static void mapDateFields(XObject obj, JSONObject src, String[][] dateMap) {
        for (String[] field : dateMap) {
            obj.setAttribute(field[1], JsonValues.parseDate(JsonValues.asString(src, field[0])));
        }
    }

    private static void setStr(XObject obj, String field, String value) {
        obj.setAttribute(field, JsonValues.trimToNull(value));
    }

    private static void setLong(XObject obj, String field, Double value) {
        obj.setAttribute(field, value == null ? null : value.longValue());
    }

    private static String mergeDateTime(JSONObject hdr) {
        String erdat = JsonValues.trimToNull(JsonValues.asString(hdr, "ERDAT"));
        String erzet = JsonValues.trimToNull(JsonValues.asString(hdr, "ERZET"));
        if (erdat == null) return null;
        Long t = erzet != null ? JsonValues.parseDateTime(erdat + " " + erzet) : JsonValues.parseDate(erdat);
        return t == null ? null : String.valueOf(t);
    }

    private List<DeliveryLine> buildDeliveryDetails(JSONArray lines, RefCache cache) {
        List<DeliveryLine> details = new ArrayList<>();
        int resolvedProduct = 0, resolvedOrder = 0;
        if (lines != null) {
            for (int i = 0; i < lines.size(); i++) {
                JSONObject item = lines.getJSONObject(i);
                if (item == null) continue;
                DeliveryDetail__c det = new DeliveryDetail__c();
                det.setEntityType(DeliveryNoteBusinessTypes.resolve("deliveryDetail__c", DeliveryNoteBusinessTypes.DELIVERY_DETAIL));

                String lineNo = JsonValues.trimToNull(JsonValues.asString(item, "LINENUMBER"));
                det.setName(lineNo != null ? lineNo : ("line" + i));
                setStr(det, "lineNumber__c", lineNo);
                // 订货号（CATALOGNUMBER → catelogNumber__c lookup，按 productCode__c 反查）
                String matNo = JsonValues.trimToNull(JsonValues.asString(item, "CATALOGNUMBER"));
                Long productId = repository.resolveByField("product", "productCode__c", matNo, cache);
                det.setCatelogNumber__c(productId);
                if (productId != null) {
                    resolvedProduct++;
                } else if (matNo != null) {
                    logger.warn("MYSE-17 未找到产品 product: productCode__c=" + matNo);
                }
                // 采购编号 / 数量
                setStr(det, "puechaseOrder__c", JsonValues.asString(item, "PURCHASEORDERNUMBER"));
                setLong(det, "quantityOrdered__c", JsonValues.parseDouble(JsonValues.asString(item, "QUANTITYORDERED")));
                setLong(det, "quantityShipped__c", JsonValues.parseDouble(JsonValues.asString(item, "QUANTITYSHIPPED")));
                // 销售订单号（ORDERNUMBER → order__c lookup + 文本兜底）
                // ⚠️ 期初数据可能无订单 → 先存 orderText__c / orderLineText__c 文本，后续刷数据回填
                String orderNo = JsonValues.trimToNull(JsonValues.asString(item, "ORDERNUMBER"));
                det.setAttribute("orderText__c", orderNo);
                Long orderId = repository.resolveByField("order__c", "orderNumberAutoGenerate__c", orderNo, cache);
                det.setOrder__c(orderId);
                if (orderId != null) {
                    resolvedOrder++;
                } else if (orderNo != null) {
                    logger.info("MYSE-17 未找到销售订单 order__c: orderNumberAutoGenerate__c=" + orderNo + "（仅存文本）");
                }
                String orderLineNo = JsonValues.trimToNull(JsonValues.asString(item, "ORDERLINENUMBER"));
                det.setAttribute("orderLineText__c", orderLineNo);
                Long orderDetailId = orderId == null || orderLineNo == null ? null
                        : repository.resolveOrderDetailByLine(orderId, String.valueOf(Integer.parseInt(orderLineNo)), cache);
                det.setOrderLineNumber__c(orderDetailId);
                if (orderId != null && orderLineNo != null && orderDetailId == null) {
                    logger.info("MYSE-17 未找到订单明细 orderDetail__c(行号=" + orderLineNo + ")，仅存文本");
                }
                String position = JsonValues.trimToNull(JsonValues.asString(item, "POSNR"));
                // 发货明细报文也可能仅提供 LINENUMBER，保留该行号作为匹配键。
                details.add(new DeliveryLine(det, position != null ? position : JsonValues.trimToNull(lineNo)));
            }
        }
        logger.info("MYSE-17 发货单明细构造完成: 条数=" + details.size()
                + ", 解析产品=" + resolvedProduct + ", 解析订单=" + resolvedOrder);
        return details;
    }

    private List<PackingDetail__c> buildPackingDetails(String dnNumber, JSONArray packs,
                                                       RefCache cache,
                                                       Map<PackingDetail__c, String> packPositions) {
        List<PackingDetail__c> packList = new ArrayList<>();
        int resolvedProduct = 0;
        if (packs != null) {
            for (int i = 0; i < packs.size(); i++) {
                JSONObject item = packs.getJSONObject(i);
                if (item == null) continue;
                PackingDetail__c pk = new PackingDetail__c();
                pk.setEntityType(DeliveryNoteBusinessTypes.resolve("packingDetail__c", DeliveryNoteBusinessTypes.PACKING_DETAIL));

                String box = JsonValues.trimToNull(JsonValues.asString(item, "BOXNUMBER"));
                pk.setName(box != null ? box : ("box" + i));
                setStr(pk, "boxNumber__c", box);
                // 货号（CATALOGNUMBER → catelogNumber__c lookup）
                String matNo = JsonValues.trimToNull(JsonValues.asString(item, "CATALOGNUMBER"));
                Long productId = repository.resolveByField("product", "productCode__c", matNo, cache);
                pk.setCatelogNumber__c(productId);
                if (productId != null) {
                    resolvedProduct++;
                } else if (matNo != null) {
                    logger.warn("MYSE-17 未找到产品 product: productCode__c=" + matNo);
                }
                // 数量 / 托盘号（注意平台字段名 palletNumbe__c 缺 'r'）
                setLong(pk, "quantity__c", JsonValues.parseDouble(JsonValues.asString(item, "QUANTITY")));
                setStr(pk, "palletNumbe__c", JsonValues.asString(item, "PALLETNUMBER"));
                // POSNR 是匹配键，关系字段在发货明细插入后回填记录 ID。
                String position = JsonValues.trimToNull(JsonValues.asString(item, "POSNR"));
                if (position != null) {
                    packPositions.put(pk, position);
                }
                pk.setDeliveryNo__c(dnNumber);
                packList.add(pk);
            }
        }
        logger.info("MYSE-17 装箱单明细构造完成: 条数=" + packList.size() + ", 解析产品=" + resolvedProduct
                + ", 有POSNR待关联=" + packPositions.size()
                + ", 缺POSNR=" + (packList.size() - packPositions.size()));
        return packList;
    }
}
