package other.xsy.myse.apis.invoice;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.ProformaInvoice__c;
import com.rkhd.platform.sdk.data.model.ProformaInvoiceDetail__c;
import com.rkhd.platform.sdk.exception.CustomConfigException;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.service.CustomConfigService;
import static other.xsy.myse.utils.JsonValues.getItems;

import java.util.*;

import other.xsy.myse.apis.*;

/** 本领域配置、处理状态和共用取值方法。 */
abstract class InvoiceSupport  {

    protected static final Logger logger = LoggerFactory.getLogger();
    protected static final Long PROFORMA_INVOICE_BUSI_TYPE;
    protected static final Long PROFORMA_INVOICE_DETAIL_BUSI_TYPE;
    static {
        try {
            CustomConfigService instance = CustomConfigService.instance();
            Map<String, String> configSet = instance.getConfigSet("entityType");
            PROFORMA_INVOICE_BUSI_TYPE=Long.parseLong(configSet.get("PROFORMA_INVOICE_BUSI_TYPE"));
            PROFORMA_INVOICE_DETAIL_BUSI_TYPE=Long.parseLong(configSet.get("PROFORMA_INVOICE_DETAIL_BUSI_TYPE"));
        } catch (CustomConfigException e) {
            throw new RuntimeException(e);
        }
    }
    protected static final Map<String, Integer> PAYERCOND_TO_CODE = new HashMap<String, Integer>();
    static {
        PAYERCOND_TO_CODE.put("下月1日或15日到期", 17);
    }
    protected List<JSONObject> splitContainers(JSONObject root) {
        List<JSONObject> containers = new ArrayList<>();
        JSONArray outputItems = getItems(root, "T_OUTPUT");
        if (outputItems != null && !outputItems.isEmpty()) {
            for (int i = 0; i < outputItems.size(); i++) {
                JSONObject one = outputItems.getJSONObject(i);
                if (one == null) {
                    logger.warn("MYSE-16 T_OUTPUT 第 " + i + " 条为空，跳过");
                    continue;
                }
                containers.add(one);
            }
            logger.info("MYSE-16 报文格式: T_OUTPUT 批量包装, 单据数=" + containers.size());
        } else {
            containers.add(root);
        }
        return containers;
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
