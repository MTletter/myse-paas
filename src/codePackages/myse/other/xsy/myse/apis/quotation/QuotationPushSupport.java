package other.xsy.myse.apis.quotation;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.QuoteDetail__c;
import com.rkhd.platform.sdk.data.model.Quote__c;
import com.rkhd.platform.sdk.exception.CustomConfigException;
import com.rkhd.platform.sdk.service.CustomConfigService;

import java.util.*;

import other.xsy.myse.apis.*;

/** 本领域配置、处理状态和共用取值方法。 */
abstract class QuotationPushSupport extends SapPushBaseApi {

    protected String tag() {
        return TAG;
    }
    protected Long messageCenterBusiType() {
        return MESSAGE_CENTER_BUSI_TYPE;
    }
    protected static final String TAG = "MYSE-14";
    protected static final Long QUOTE_BUSI_TYPE;
    protected static final Long QUOTE_DETAIL_BUSI_TYPE;
    protected static final Long MESSAGE_CENTER_BUSI_TYPE;
    protected static final int MSG_TYPE_TODO = 1;
    protected static final int MSG_STATUS_CHANGED = 6;
    protected static final String QUOTE_STATUS_REJECTED_API_KEY = "5";
    protected static final String QUOTE_STATUS_REJECTED_LABEL = "全部拒单";
    static {
        try {
            CustomConfigService instance = CustomConfigService.instance();
            Map<String, String> configSet = instance.getConfigSet("entityType");
            QUOTE_BUSI_TYPE=Long.parseLong(configSet.get("QUOTE_BUSI_TYPE"));
            QUOTE_DETAIL_BUSI_TYPE=Long.parseLong(configSet.get("QUOTE_DETAIL_BUSI_TYPE"));
            MESSAGE_CENTER_BUSI_TYPE=Long.parseLong(configSet.get("MessageCenter"));
        } catch (CustomConfigException e) {
            throw new RuntimeException(e);
        }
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
    protected static class Doc {
        JSONObject hdr;
        JSONArray dtl;
        String orderNumber;
        String bukrs;
        String returnMsg;
        String sapQuotationOrderNo;
        Long quoteId;
        int changedCount;
        String pmsFlag;
        String pmsId;
        String actionCode;
    }
    protected static class PendingQuote {
        Quote__c q;
        Doc doc;
        Integer oldStatus;
        Integer newStatus;
        String oldStatusLabel;
        String newStatusLabel;
        Long notifyAccountId;
        Long notifyOwnerId;
    }
    protected static class PendingDetail {
        QuoteDetail__c d;
        Doc doc;
        Long quoteId;
        String posKey;
        Long rdd;
        boolean dateChanged;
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
    protected boolean isRejectedStatus(Integer oldStatus,
                                     Map<String, Integer> apiKeyToValue,
                                     Map<Integer, String> valueToLabel) {
        if (oldStatus == null) {
            return false;
        }
        if (apiKeyToValue != null) {
            Integer rejectedValue = apiKeyToValue.get(QUOTE_STATUS_REJECTED_API_KEY);
            if (rejectedValue != null && rejectedValue.equals(oldStatus)) {
                return true;
            }
        }
        if (valueToLabel != null && QUOTE_STATUS_REJECTED_LABEL.equals(valueToLabel.get(oldStatus))) {
            return true;
        }
        return false;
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
