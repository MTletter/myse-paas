package other.xsy.myse.apis.quotation;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.QuoteDetail__c;
import com.rkhd.platform.sdk.data.model.Quote__c;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import other.xsy.myse.apis.push.PushNotifications;
import other.xsy.myse.apis.push.SapDocumentParser;
import other.xsy.myse.utils.EntityTypes;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** 单据处理状态和本领域配置。 */
abstract class QuotationPushSupport {
    protected static final Logger logger = LoggerFactory.getLogger();
    protected static final String TAG = "MYSE-14";
    protected static final Long QUOTE_BUSI_TYPE;
    protected static final Long QUOTE_DETAIL_BUSI_TYPE;
    protected static final PushNotifications MESSAGES;

    static {
        EntityTypes types = new EntityTypes();
        QUOTE_BUSI_TYPE = types.required("QUOTE_BUSI_TYPE");
        QUOTE_DETAIL_BUSI_TYPE = types.required("QUOTE_DETAIL_BUSI_TYPE");
        MESSAGES = new PushNotifications(TAG, types.required("MessageCenter"));
    }

    protected static final Map<String, Integer> SAP_UNIT_TO_CODE;
    static {
        Map<String, Integer> m = new HashMap<>();
        m.put("PC", 1); m.put("ST", 1); m.put("EA", 1);    // 件 Piece / Stück / Each
        m.put("BOX", 7); m.put("CASE", 7);                 // 箱
        m.put("SET", 11);                                  // 套
        m.put("KG", 8);                                    // 公斤
        m.put("G", 18); m.put("GR", 18);                   // 克
        m.put("T", 15);                                    // 吨
        m.put("M", 4);                                     // 米
        m.put("L", 17); m.put("LR", 17);                   // 公升
        m.put("HR", 2);                                    // 小时
        m.put("BAG", 10);                                  // 袋
        m.put("DRUM", 6);                                  // 桶
        m.put("ROLL", 20);                                 // 卷
        m.put("PAC", 16);                                  // 包
        SAP_UNIT_TO_CODE = Collections.unmodifiableMap(m);
    }
    /** 每次推送独立创建，避免关联数据在不同请求之间共享。 */
    protected static class References {
        Map<String, JSONObject> quotes;
        Map<String, Long> accounts;
        Map<String, Long> salesOrgs;
        Map<String, Long> products;
        Map<Long, Map<Long, String>> pricesByOrg;
        Map<String, Integer> statusValues;
        Map<Integer, String> statusLabels;
        Map<Long, Map<String, ExistingDetail>> details;
    }

    protected static class Doc extends SapDocumentParser.Document {
        Long quoteId;
        String pmsFlag;
        String pmsId;
    }

    protected static class PendingQuote {
        Quote__c quote;
        Doc doc;
        Integer oldStatus;
        Integer newStatus;
        String oldStatusLabel;
        String newStatusLabel;
        Long notifyAccountId;
        Long notifyOwnerId;
    }

    protected static class PendingDetail {
        QuoteDetail__c detail;
        Long quoteId;
        String posKey;
    }

    protected static class ExistingDetail {
        Long id;
        Long requestedDeliveryDate;
    }

    protected Integer extractStatusValue(Object o, Map<String, Integer> apiKeyToValue,
                                       Map<Integer, String> valueToLabel) {
        if (o == null) {
            return null;
        }
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            return a.isEmpty() ? null : extractStatusValue(a.get(0), apiKeyToValue, valueToLabel);
        }
        if (o instanceof Number) {
            return ((Number) o).intValue();
        }
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            Object v = j.get("value");
            if (v == null) {
                v = j.get("id");
            }
            return extractStatusValue(v, apiKeyToValue, valueToLabel);
        }
        String s = o.toString().trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(s);
        } catch (Exception ignore) {
        }
        if (valueToLabel != null) {
            for (Map.Entry<Integer, String> e : valueToLabel.entrySet()) {
                if (s.equals(e.getValue())) {
                    return e.getKey();
                }
            }
        }
        if (apiKeyToValue != null) {
            Integer v = apiKeyToValue.get(s);
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    protected String normalizePos(String p) {
        if (p == null) {
            return null;
        }
        String s = p.trim();
        if (s.isEmpty()) {
            return null;
        }
        String stripped = s.replaceFirst("^0+", "");
        return stripped.isEmpty() ? "0" : stripped;
    }

    protected Integer mapSalesUnit(String sapUnit) {
        if (sapUnit == null) {
            return null;
        }
        return SAP_UNIT_TO_CODE.get(sapUnit.trim().toUpperCase(Locale.ROOT));
    }

}
