package other.xsy.myse.apis.push;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import other.xsy.myse.utils.ApiLog;
import other.xsy.myse.utils.SapEnvelope;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

import static other.xsy.myse.apis.push.SapDocumentValues.text;

/** MYSE-14/15 单据拆包。单据号、默认操作按接口区分。 */
public enum SapDocumentParser {
    QUOTATION("MYSE-14", "报价单", "quoteNumber", "U"),
    ORDER("MYSE-15", "订单", "orderNumber", "A");

    private static final Logger logger = LoggerFactory.getLogger();
    private final String tag;
    private final String label;
    private final String numberKey;
    private final String defaultAction;

    SapDocumentParser(String tag, String label, String numberKey, String defaultAction) {
        this.tag = tag;
        this.label = label;
        this.numberKey = numberKey;
        this.defaultAction = defaultAction;
    }

    public static class Document {
        public JSONObject header;
        public JSONArray details;
        public String orderNumber;
        public String bukrs;
        public String returnMsg;
        public String actionCode;
    }

    public <D extends Document> List<D> parse(JSONObject root, Supplier<D> factory) {
        List<D> docs = new ArrayList<>();
        for (JSONObject container : SapEnvelope.containers(root, items(root, "T_OUTPUT"), tag)) {
            String action = action(container);
            JSONArray headers = headers(container);
            if (headers == null || headers.isEmpty()) {
                continue;
            }
            boolean single = headers.size() == 1;
            JSONArray details = items(container, "T_ZORDER_DTL");
            String company = text(container, "E_BUKRS");
            String message = text(container.getJSONObject("E_RES_ORDERS_LINE"), "RETURNMESSAGE");
            for (int i = 0; i < headers.size(); i++) {
                JSONObject header = headers.getJSONObject(i);
                if (header == null) {
                    logger.warn(tag + " T_ZORDER_HDR 第 " + i + " 条为空，跳过");
                    continue;
                }
                String number = text(header, "ORDERNUMBER");
                if (number == null) {
                    number = text(container, "E_DOCNUMBER");
                }
                if (number == null) {
                    logger.error(tag + " 第 " + i + " 条" + label + "缺少" + label + "号(ORDERNUMBER/E_DOCNUMBER)，跳过");
                    continue;
                }
                D doc = factory.get();
                doc.header = header;
                doc.orderNumber = number;
                doc.actionCode = action;
                String bukrs = text(header, "E_BUKRS");
                doc.bukrs = bukrs != null ? bukrs : company;
                JSONObject result = header.getJSONObject("E_RES_ORDERS_LINE");
                doc.returnMsg = result == null ? message : text(result, "RETURNMESSAGE");
                // 仅单头可以回退到容器明细。显式空 item 表示空行集，不能再回退。
                doc.details = items(header, "T_ZORDER_DTL");
                if (doc.details == null && single) {
                    doc.details = details;
                } else if (doc.details == null) {
                    logger.warn(tag + " 批量模式第 " + i + " 条" + label
                            + "无内联 T_ZORDER_DTL，明细视为空: " + numberKey + "=" + number);
                }
                docs.add(doc);
            }
        }
        return docs;
    }

    private String action(JSONObject container) {
        String action = text(container, "E_ACTCODE");
        if (action == null) {
            return defaultAction;
        }
        action = action.toUpperCase(Locale.ROOT);
        if (!"A".equals(action) && !"C".equals(action) && !"U".equals(action) && !"D".equals(action)) {
            logger.warn(tag + " 未知操作码 E_ACTCODE=" + action + "，按 upsert 处理");
        }
        return action;
    }

    private JSONArray headers(JSONObject container) {
        JSONArray headers = items(container, "T_ZORDER_HDR");
        if (headers == null || headers.isEmpty()) {
            logger.warn(tag + " T_ZORDER_HDR 为空，忽略");
        } else if (headers.size() > 1) {
            logger.info(tag + " 入参(批量): 条数=" + headers.size());
        } else {
            logger.info(tag + " 入参(单条): " + ApiLog.summary(container));
            logger.debug(tag + " 入参(单条): " + container.toJSONString());
        }
        return headers;
    }

    private static JSONArray items(JSONObject source, String field) {
        JSONObject wrapper = source == null ? null : source.getJSONObject(field);
        if (wrapper == null) {
            return null;
        }
        Object item = wrapper.get("item");
        if (item instanceof JSONArray) {
            return (JSONArray) item;
        }
        JSONArray rows = new JSONArray();
        if (item != null) {
            rows.add(item);
        }
        return rows;
    }
}
