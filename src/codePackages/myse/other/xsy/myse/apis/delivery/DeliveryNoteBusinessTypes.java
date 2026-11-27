package other.xsy.myse.apis.delivery;

import java.util.HashMap;
import java.util.Map;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.exception.CustomConfigException;
import com.rkhd.platform.sdk.http.RkhdHttpClient;
import com.rkhd.platform.sdk.http.RkhdHttpData;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.service.CustomConfigService;

/** 发货单相关业务类型配置及元数据解析，保留原懒加载和缓存规则。 */
final class DeliveryNoteBusinessTypes {
    private static final Logger logger = LoggerFactory.getLogger();
    /** 发货单 delivery__c */
    static final Long DELIVERY;
    /** 发货单明细 deliveryDetail__c */
    static final Long DELIVERY_DETAIL;
    /** 装箱单明细 packingDetail__c */
    static final Long PACKING_DETAIL;
    /**
     * 删除留存对象 deliveryDeleteLog__c 的业务类型。
     * 为 null 表示配置集里没配该项 → 删除留存自动降级为「只删不记」，不阻断删除主流程。
     */
    static final Long DELETE_LOG;

    /** 运行时解析结果缓存（对象 apiKey → busiType id） */
    private static final Map<String, Long> CACHE = new HashMap<>();

    static {
        Long delivery = null, detail = null, packing = null, deleteLog = null;
        try {
            Map<String, String> configSet = CustomConfigService.instance().getConfigSet("entityType");
            delivery = parseLong(configSet.get("DELIVERY_BUSI_TYPE"));
            detail = parseLong(configSet.get("DELIVERY_DETAIL_BUSI_TYPE"));
            packing = parseLong(configSet.get("PACKING_DETAIL_BUSI_TYPE"));
            deleteLog = parseLong(configSet.get("DELIVERY_DELETE_LOG_BUSI_TYPE"));
        } catch (CustomConfigException e) {
            throw new RuntimeException(e);
        }
        DELIVERY = delivery;
        DELIVERY_DETAIL = detail;
        PACKING_DETAIL = packing;
        DELETE_LOG = deleteLog;
        if (DELETE_LOG == null) {
            logger.warn("MYSE-17 配置集 entityType 缺少 DELIVERY_DELETE_LOG_BUSI_TYPE，"
                    + "发货单删除留存功能将降级为不记录（不影响删除主流程）");
        }
    }

    private DeliveryNoteBusinessTypes() {
    }

    /**
     * 解析对象的业务类型（当前租户自适应）。
     *
     * @param entityApiName 对象 apiKey，如 deliveryDetail__c
     * @param fallback      解析不到时的兜底值（配置集常量，可为 null）
     * @return 业务类型 id；两者都拿不到时返回 null（交由平台用默认业务类型）
     */
    static Long resolve(String entityApiName, Long fallback) {
        if (CACHE.containsKey(entityApiName)) {
            Long cached = CACHE.get(entityApiName);
            return cached != null ? cached : fallback;
        }
        Long id = null;
        try {
            RkhdHttpData httpData = RkhdHttpData.newBuilder()
                    .callString("/rest/metadata/v3.1/xobjects/" + entityApiName + "/busiTypes")
                    .callType("GET")
                    .build();
            String respStr = RkhdHttpClient.instance().performRequest(httpData);
            if (respStr != null && !respStr.trim().isEmpty()) {
                JSONArray arr = extractBusiTypes(JSON.parseObject(respStr));
                if (arr != null && !arr.isEmpty()) {
                    Object bid = arr.getJSONObject(0).get("id");
                    if (bid != null) {
                        id = Long.parseLong(bid.toString());
                    }
                }
            }
        } catch (Exception e) {
            logger.warn("MYSE-17 解析业务类型失败 entity=" + entityApiName + " : " + e.getMessage());
        }
        CACHE.put(entityApiName, id);
        if (id == null) {
            logger.warn("MYSE-17 未解析到 " + entityApiName + " 的业务类型，回退配置集值 " + fallback);
        }
        return id != null ? id : fallback;
    }

    /** 从元数据响应里取出业务类型数组（兼容多种返回结构） */
    private static JSONArray extractBusiTypes(JSONObject resp) {
        if (resp == null) {
            return null;
        }
        if (resp.get("data") instanceof JSONArray) {
            return resp.getJSONArray("data");
        }
        if (resp.get("records") instanceof JSONArray) {
            return resp.getJSONArray("records");
        }
        if (resp.get("data") instanceof JSONObject) {
            JSONObject d = resp.getJSONObject("data");
            if (d.get("records") instanceof JSONArray) {
                return d.getJSONArray("records");
            }
        }
        return null;
    }

    /** 安全转 Long：空值/非数字返回 null（不抛 NumberFormatException，避免类加载失败整个接口挂掉） */
    private static Long parseLong(String s) {
        if (s == null || s.trim().isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            logger.warn("MYSE-17 业务类型配置值非法: " + s);
            return null;
        }
    }
}
