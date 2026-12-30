package other.xsy.myse.apis.order;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.OrderDetail__c;
import com.rkhd.platform.sdk.data.model.Order__c;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.model.XObject;
import other.xsy.myse.apis.push.PushNotifications;
import other.xsy.myse.apis.push.SapDocumentParser;
import other.xsy.myse.utils.EntityTypes;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static other.xsy.myse.apis.push.SapDocumentValues.normalizeKunnr;
import static other.xsy.myse.apis.push.SapDocumentValues.trimToNull;

/** 单据处理状态和本领域配置。 */
abstract class OrderPushSupport {
    protected static final Logger logger = LoggerFactory.getLogger();
    protected static final String TAG = "MYSE-15";
    protected static final int SHIPPING_POINT_LIMIT = 5000;
    protected static final String MODIFIABLE_FIELD_ORDER = "modifiable__c";
    protected static final String ADRESS_MODIFIABLE_FIELD_ORDER = "adress_Modifiable__c";
    protected static final String MTVFP_FIELD_DETAIL = "mtvfp__c";
    protected static final String MODIFIABLE_FIELD_DETAIL = "modifiable__c";
    protected static final String ADRESS_MODIFIABLE_FIELD_DETAIL = "adress_Modifiable__c";
    protected static final Long ORDER_BUSI_TYPE;
    protected static final Long ORDER_DETAIL_BUSI_TYPE;
    protected static final PushNotifications MESSAGES;
    protected static final int MSG_TYPE_SUBSCRIBE = 2;

    static {
        EntityTypes types = new EntityTypes();
        ORDER_BUSI_TYPE = types.required("ORDER_BUSI_TYPE");
        ORDER_DETAIL_BUSI_TYPE = types.required("ORDER_DETAIL_BUSI_TYPE");
        MESSAGES = new PushNotifications(TAG, types.required("MessageCenter"));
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
    /** 每次推送独立创建，避免关联数据在不同请求之间共享。 */
    protected static class References {
        Map<String, JSONObject> quotes;
        Map<String, Long> accounts;
        Map<String, Long> salesOrgs;
        Map<String, Long> products;
        Map<Long, Map<Long, String>> pricesByOrg;
        Map<String, JSONObject> orders;
        Map<String, Long> shipTo;
        Map<String, Integer> orderStatus;
        Map<String, Integer> lineStatus;
        Map<Integer, String> lineLabels;
        Map<String, String> shippingPoints;
        Map<Long, Map<Integer, ExistingDetail>> details;
    }

    protected static class Doc extends SapDocumentParser.Document {
        Long orderId;
        Long accountId;
        boolean orderWritten;
        Long sourceQuoteId;
        String sourceQuoteVerifier;
        String verifierName;
        String pmsFlag;
        String pmsId;
    }

    protected static class PendingOrder {
        Order__c order;
        Doc doc;
    }

    protected static class PendingDetail {
        OrderDetail__c detail;
        Doc doc;
        Long orderId;
        Integer posKey;
        Long requestedDate;
        String subscribedStatusChange;
        String subscribedPromiseDateChange;
        boolean written;
    }

    protected static class ExistingDetail {
        Long id;
        Long requestedDeliveryDate;
        Long promiseDate;
        Integer lineStatus;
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

    protected void setSapFlag(XObject record, String sapValue, String field, Doc doc, String pos) {
        String value = trimToNull(sapValue);
        record.setAttribute(field, value);
        logger.info(TAG + " 写入 " + field + "=" + value + ", orderNumber=" + doc.orderNumber
                + (pos == null ? "" : ", 行号=" + pos));
    }
}
