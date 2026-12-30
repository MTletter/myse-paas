package other.xsy.myse.apis.invoice;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.ProformaInvoiceDetail__c;
import com.rkhd.platform.sdk.data.model.ProformaInvoice__c;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import other.xsy.myse.utils.EntityTypes;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 本领域配置、处理状态和共用取值方法。 */
abstract class InvoiceSupport {

    protected static final Logger logger = LoggerFactory.getLogger();
    protected static final Long PROFORMA_INVOICE_BUSI_TYPE;
    protected static final Long PROFORMA_INVOICE_DETAIL_BUSI_TYPE;

    static {
        EntityTypes types = new EntityTypes();
        PROFORMA_INVOICE_BUSI_TYPE = types.required("PROFORMA_INVOICE_BUSI_TYPE");
        PROFORMA_INVOICE_DETAIL_BUSI_TYPE = types.required("PROFORMA_INVOICE_DETAIL_BUSI_TYPE");
    }

    protected static final Map<String, Integer> PAYERCOND_TO_CODE = new HashMap<String, Integer>();
    static {
        PAYERCOND_TO_CODE.put("下月1日或15日到期", 17);
    }

    protected static class PreparedInvoice {
        JSONObject result = new JSONObject();
        String actionCode = "A";
        String invNumber;
        boolean isDelete = false;
        boolean isNew = true;
        boolean failed = false;
        ProformaInvoice__c invoice;
        List<ProformaInvoiceDetail__c> details = new ArrayList<>();
        Long invoiceId;
        int deletedItemCount;
        int insertedCount;
    }

    protected static class RefCache {
        Map<String, Long> invoiceByName = new HashMap<>();
        Map<String, Long> deliveryByNo = new HashMap<>();
        Map<String, Long> saleorgByName = new HashMap<>();
        Map<String, Long> accountByKunnr = new HashMap<>();
        Map<String, Long> productByCode = new HashMap<>();
        Map<String, Long> orderByNo = new HashMap<>();
        Map<Long, Map<String, Long>> orderPosByOrder = new HashMap<>();
        Map<Long, List<Long>> childIdsByInvoice = new HashMap<>();
        boolean disabled = false;
        Set<String> failedLookups = new HashSet<>();
        void markFailed(String entity, String field) {
            failedLookups.add(entity + "#" + field);
        }
        boolean isFailed(String entity, String field) {
            return failedLookups.contains(entity + "#" + field);
        }
        Map<String, Long> mapFor(String entity, String field) {
            if ("delivery__c".equals(entity) && "delivery__c".equals(field)) {
                return deliveryByNo;
            }
            if ("account".equals(entity) && "kunnr__c".equals(field)) {
                return accountByKunnr;
            }
            if ("product".equals(entity) && "productCode__c".equals(field)) {
                return productByCode;
            }
            if ("order__c".equals(entity) && "orderNumberAutoGenerate__c".equals(field)) {
                return orderByNo;
            }
            if ("saleorg__c".equals(entity) && "name".equals(field)) {
                return saleorgByName;
            }
            if ("proformaInvoice__c".equals(entity) && "name".equals(field)) {
                return invoiceByName;
            }
            return null;
        }
    }

    protected static final int BATCH_SIZE = 200;
    protected static final int PAGE_LIMIT = 300;
    protected static final int MAX_FETCH_ROWS = 50000;
    protected String normalizeKey(String entity, String field, String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        if ("account".equals(entity) && "kunnr__c".equals(field)) {
            try {
                v = Integer.parseInt(v) + "";
            } catch (Exception ignore) {
            }
        }
        return v;
    }

}
