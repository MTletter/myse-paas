package other.xsy.myse.apis.material;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.exception.CustomConfigException;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.service.CustomConfigService;
import other.xsy.myse.utils.XoqlRecords;
import static other.xsy.myse.utils.JsonValues.normalizeToArray;
import other.xsy.myse.utils.QueryUtil;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import other.xsy.myse.apis.*;

/** 本领域配置、处理状态和共用取值方法。 */
abstract class MaterialSupport  {

    protected static final Logger logger = LoggerFactory.getLogger();
    protected static final String TAG = "MYSE-11";
    protected static final int CHILD_BATCH_SIZE = 200;
    protected static final Long PRODUCT_BUSI_TYPE ;
    protected static final Long PRODUCT_PARENT_ID;
    protected static final Long PRODUCT_ORG_BUSI_TYPE;
    protected static final Map<String, Integer> DIS_CHANNEL_LABEL_TO_VALUE = new HashMap<String, Integer>();
    protected static volatile long disChannelMapAt = 0L;
    protected static final long PICK_MAP_TTL = 30L * 60L * 1000L;
    protected static final Long PRODUCT_PACK_BUSI_TYPE;
    static {
        try {
            CustomConfigService instance = CustomConfigService.instance();
            Map<String, String> configSet = instance.getConfigSet("entityType");
            PRODUCT_BUSI_TYPE=Long.parseLong(configSet.get("PRODUCT_BUSI_TYPE"));
            PRODUCT_PARENT_ID=Long.parseLong(configSet.get("PRODUCT_PARENT_ID"));
            PRODUCT_ORG_BUSI_TYPE=Long.parseLong(configSet.get("PRODUCT_ORG_BUSI_TYPE"));
            PRODUCT_PACK_BUSI_TYPE=Long.parseLong(configSet.get("PRODUCT_PACK_BUSI_TYPE"));
        } catch (CustomConfigException e) {
            throw new RuntimeException(e);
        }
    }
    protected String productOrgKey(Long productId, Long salesOrgId, Integer channel) {
        return productId + "|" + (salesOrgId == null ? "" : salesOrgId) + "|" + (channel == null ? "" : channel);
    }
    protected Integer normalizeDisChannel(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number) {
            return ((Number) raw).intValue();
        }
        if (raw instanceof JSONArray) {
            JSONArray arr = (JSONArray) raw;
            return arr.isEmpty() ? null : normalizeDisChannel(arr.get(0));
        }
        if (raw instanceof JSONObject) {
            JSONObject jo = (JSONObject) raw;
            Object code = jo.get("optionCode") != null ? jo.get("optionCode") : jo.get("optionApiKey");
            if (code == null) {
                code = jo.get("value");
            }
            if (code == null) {
                code = jo.get("id");
            }
            return code == null ? null : normalizeDisChannel(code);
        }
        String s = String.valueOf(raw).trim();
        if (s.isEmpty()) {
            return null;
        }
        Integer byLabel = disChannelLabelToValue().get(s);
        if (byLabel != null) {
            return byLabel;
        }
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            logger.warn(TAG + " 分销渠道归一失败，按空处理: " + s + "（会导致唯一键对不上、可能重复创建）");
            return null;
        }
    }
    protected Map<String, Integer> disChannelLabelToValue() {
        long at = disChannelMapAt;
        if (at > 0L && (System.currentTimeMillis() - at) < PICK_MAP_TTL) {
            return DIS_CHANNEL_LABEL_TO_VALUE;
        }
        Map<String, Integer> result = new HashMap<String, Integer>();
        try {
            Map<String, Map<Integer, String>> all =
                    QueryUtil.getPicklistDescriptionValueToLabel("productOrg__c");
            Map<Integer, String> valueToLabel = all.get("disChannel__c");
            if (valueToLabel != null) {
                for (Map.Entry<Integer, String> e : valueToLabel.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        result.put(e.getValue().trim(), e.getKey());
                    }
                }
            }
        } catch (Exception e) {
            logger.error(TAG + " 读取 productOrg__c.disChannel__c 选项集失败: " + e.getMessage(), e);
        }
        DIS_CHANNEL_LABEL_TO_VALUE.clear();
        DIS_CHANNEL_LABEL_TO_VALUE.putAll(result);
        disChannelMapAt = System.currentTimeMillis();
        return DIS_CHANNEL_LABEL_TO_VALUE;
    }
    protected JSONArray extractRecords(JSONObject resp) {
        return XoqlRecords.masterData(resp);
    }
    protected Set<String> collectSalesOrgNames(JSONArray materials) {
        Set<String> names = new HashSet<>();
        for (int i = 0; i < materials.size(); i++) {
            JSONObject material = materials.getJSONObject(i);
            if (material == null) {
                continue;
            }
            JSONArray salesArea = normalizeToArray(material.get("SALES_AREA_INFO"));
            if (salesArea == null) {
                continue;
            }
            for (int j = 0; j < salesArea.size(); j++) {
                JSONObject item = salesArea.getJSONObject(j);
                if (item == null) {
                    continue;
                }
                String code = item.getString("SALES_ORG");
                if (code != null && !code.trim().isEmpty()) {
                    names.add(code.trim());
                }
            }
        }
        return names;
    }
    protected Set<String> collectMaterialNos(JSONArray materials) {
        Set<String> materialNos = new HashSet<>();
        for (int i = 0; i < materials.size(); i++) {
            JSONObject material = materials.getJSONObject(i);
            if (material == null) {
                continue;
            }
            String materialNo = material.getString("MATERIAL_NO");
            if (materialNo != null && !materialNo.trim().isEmpty()) {
                materialNos.add(materialNo.trim());
            }
        }
        return materialNos;
    }
    protected Double parseDouble(String s) {
        if (s == null || s.trim().isEmpty()) {
            return null;
        }
        try {
            return Double.parseDouble(s.trim());
        } catch (Exception e) {
            logger.warn(TAG + " 数值解析失败: " + s);
            return null;
        }
    }
    protected Long parseLong(String s) {
        if (s == null || s.trim().isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            try {
                return Math.round(Double.parseDouble(s.trim()));
            } catch (Exception e2) {
                logger.warn(TAG + " 长整型解析失败: " + s);
                return null;
            }
        }
    }
    protected Integer parseInteger(String s) {
        if (s == null || s.trim().isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            logger.warn(TAG + " 整型解析失败: " + s);
            return null;
        }
    }

}
