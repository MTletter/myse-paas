package other.xsy.myse.apis.order;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.Order__c;
import com.rkhd.platform.sdk.data.model.OrderDetail__c;
import com.rkhd.platform.sdk.exception.CustomConfigException;
import com.rkhd.platform.sdk.service.CustomConfigService;
import java.util.*;

import other.xsy.myse.apis.*;

/** 本领域配置、处理状态和共用取值方法。 */
abstract class OrderPushSupport extends SapPushBaseApi {

    protected String tag() {
        return TAG;
    }
    protected Long messageCenterBusiType() {
        return MESSAGE_CENTER_BUSI_TYPE;
    }
    protected static final String TAG = "MYSE-15";
    protected static final int SHIPPING_POINT_LIMIT = 5000;
    protected static final String MODIFIABLE_FIELD_ORDER = "modifiable__c";
    protected static final String ADRESS_MODIFIABLE_FIELD_ORDER = "adress_Modifiable__c";
    protected static final String MTVFP_FIELD_DETAIL = "mtvfp__c";
    protected static final String MODIFIABLE_FIELD_DETAIL = "modifiable__c";
    protected static final String ADRESS_MODIFIABLE_FIELD_DETAIL = "adress_Modifiable__c";
    protected static final Long ORDER_BUSI_TYPE ;
    protected static final Long ORDER_DETAIL_BUSI_TYPE ;
    protected static final Long MESSAGE_CENTER_BUSI_TYPE;
    protected static final int MSG_TYPE_SUBSCRIBE = 2;
    static {
        try {
            CustomConfigService instance = CustomConfigService.instance();
            Map<String, String> configSet = instance.getConfigSet("entityType");
            ORDER_BUSI_TYPE=Long.parseLong(configSet.get("ORDER_BUSI_TYPE"));
            ORDER_DETAIL_BUSI_TYPE=Long.parseLong(configSet.get("ORDER_DETAIL_BUSI_TYPE"));
            MESSAGE_CENTER_BUSI_TYPE=Long.parseLong(configSet.get("MessageCenter"));
        } catch (CustomConfigException e) {
            throw new RuntimeException(e);
        }
    }
    protected static final Map<String, Integer> SAP_CREDIT_STATUS_TO_CODE;
    static {
        Map<String, Integer> m = new HashMap<>();
        m.put("OK", 1);
        m.put("OKFORCASH", 2);
        m.put("OVERNONDP", 3);
        m.put("OVERDP", 4);
        m.put("CHECKING", 5);
        SAP_CREDIT_STATUS_TO_CODE = Collections.unmodifiableMap(m);
    }
    protected static class Doc {
        JSONObject hdr;
        JSONArray dtl;
        String orderNumber;
        String bukrs;
        String returnMsg;
        Long orderId;
        Long accountId;
        Long sourceQuoteId;
        String sourceQuoteVerifier;
        String verifierName;
        String pmsFlag;
        String pmsId;
        String actionCode;
    }
    protected static class PendingOrder {
        Order__c o;
        Doc doc;
    }
    protected static class PendingDetail {
        OrderDetail__c d;
        Doc doc;
        Long orderId;
        Integer posKey;
        Long rdd;
        Long pd;
        boolean written;
    }
    protected static class ExistingDetail {
        Long id;
        Long requestedDeliveryDate;
        Long promiseDate;
        Integer lineItemStatus__c;
        Boolean subscribe__c;
    }
    protected String normalizeKunnr(String s) {
        if (s == null) {
            return null;
        }
        String v = s.trim();
        if (v.isEmpty()) {
            return null;
        }
        try {
            return String.valueOf(Long.parseLong(v));
        } catch (Exception e) {
            return v;
        }
    }
    protected String shipToKey(Long accountId, String kunnr) {
        return accountId + "#" + normalizeKunnr(kunnr);
    }
    protected Integer parsePosKey(String pos) {
        if (pos == null) {
            return null;
        }
        String s = pos.trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return Integer.valueOf(s);
        } catch (Exception e) {
            return null;
        }
    }
    protected Integer mapCreditStatus(String sapStatus) {
        if (sapStatus == null) {
            return null;
        }
        return SAP_CREDIT_STATUS_TO_CODE.get(sapStatus.trim().toUpperCase(Locale.ROOT).replace(" ", ""));
    }
    protected void setIfPresent(Order__c o, String sapValue, String field, Doc doc) {
        String v = trimToNull(sapValue);
        if (v == null) {
            return;
        }
        o.setAttribute(field, v);
        logger.info(TAG + " 订单写入 " + field + "=" + v + ", orderNumber=" + doc.orderNumber);
    }
    protected void setIfPresent(OrderDetail__c d, String sapValue, String field, Doc doc, String pos) {
        String v = trimToNull(sapValue);
        if (v == null) {
            return;
        }
        d.setAttribute(field, v);
        logger.info(TAG + " 明细行写入 " + field + "=" + v
                + ", orderNumber=" + doc.orderNumber + ", 行号=" + pos);
    }

}
