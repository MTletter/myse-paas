package other.xsy.myse.apis.customer;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.api.annotations.*;
import com.rkhd.platform.sdk.data.model.AccountSalesOrg__c;
import com.rkhd.platform.sdk.http.RkhdHttpClient;
import com.rkhd.platform.sdk.http.RkhdHttpData;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.model.XObject;
import com.rkhd.platform.sdk.service.CustomConfigService;
import com.rkhd.platform.sdk.service.XoqlService;
import other.xsy.myse.utils.XoqlRecords;

import static other.xsy.myse.utils.JsonValues.trimToNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import other.xsy.myse.apis.*;

/** 本领域配置、处理状态和共用取值方法。 */
abstract class CustomerMasterSupport  {

    protected static final Logger logger = LoggerFactory.getLogger();
    protected static final Map<String, Long> SALES_ORG_BY_NAME = new ConcurrentHashMap<>();
    protected static final Map<String, Long> SALES_ORG_BY_CODE = new ConcurrentHashMap<>();
    protected static volatile long SALES_ORG_LOADED_AT = 0L;
    protected static final long SALES_ORG_CACHE_TTL = 30L * 60L * 1000L;
    protected static final int SALES_ORG_MAX_ROWS = 1000;
    protected static Long ParentDepartId = 4364614113724426L;
    protected static final Map<String, Long> BUSI_TYPE_CACHE = new ConcurrentHashMap<>();
    protected static final int BATCH_SIZE = 100;
     static void resolveMessageCenterEntityType() {
        try {
            Map<String, String> cfg = CustomConfigService.instance().getConfigSet("entityType");
            String v = (cfg == null) ? null : cfg.get("ParentDepartId");
            if (v != null && !v.trim().isEmpty()) {
                ParentDepartId=Long.parseLong(v);
            }
        } catch (Exception e) {
            logger.warn(" 读取自定义配置 entityType.MessageCenter 失败，使用内置默认值", e);
        }
    }
    protected List<Long> flatten(Map<Long, List<Long>> map) {
        List<Long> all = new ArrayList<>();
        if (map != null) {
            for (List<Long> l : map.values()) {
                all.addAll(l);
            }
        }
        return all;
    }
    protected List<AccountSalesOrg__c> orgStubs(List<Long> ids) {
        List<AccountSalesOrg__c> stubs = new ArrayList<>();
        for (Long id : ids) {
            AccountSalesOrg__c stub = new AccountSalesOrg__c();
            stub.setId(id);
            stubs.add(stub);
        }
        return stubs;
    }
    protected void setAttr(XObject obj, String field, String value) {
        if (value == null) {
            return;
        }
        value = value.trim();
        if (value.isEmpty()) {
            return;
        }
        obj.setAttribute(field, value);
    }
    protected String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return null;
    }
    protected String nestedBankValue(JSONObject cust, String key) {
        Object bankObj = cust.get("Bank");
        if (bankObj == null) {
            return null;
        }
        JSONObject bank = null;
        if (bankObj instanceof JSONObject) {
            bank = (JSONObject) bankObj;
        } else if (bankObj instanceof JSONArray) {
            JSONArray arr = (JSONArray) bankObj;
            if (!arr.isEmpty()) {
                Object first = arr.get(0);
                if (first instanceof JSONObject) {
                    bank = (JSONObject) first;
                }
            }
        }
        if (bank == null) {
            return null;
        }
        String v = bank.getString(key);
        return v == null || v.trim().isEmpty() ? null : v.trim();
    }
    protected String getStr(JSONObject obj, String... candidates) {
        if (obj == null) {
            return null;
        }
        for (String c : candidates) {
            Object v = obj.get(c);
            if (v != null) {
                String s = v.toString().trim();
                if (!s.isEmpty()) {
                    return s;
                }
            }
        }
        return null;
    }
    protected void ensureSaleOrgCache() {
        long now = System.currentTimeMillis();
        if (SALES_ORG_LOADED_AT > 0L && (now - SALES_ORG_LOADED_AT) < SALES_ORG_CACHE_TTL) {
            return;
        }
        synchronized (Myse13CustomerMasterApi.class) {
            now = System.currentTimeMillis();
            if (SALES_ORG_LOADED_AT > 0L && (now - SALES_ORG_LOADED_AT) < SALES_ORG_CACHE_TTL) {
                return;
            }
            Map<String, Long> byName = new HashMap<>();
            Map<String, Long> byCode = new HashMap<>();
            String xoql = "SELECT id, name, companyCode__c FROM saleorg__c LIMIT " + SALES_ORG_MAX_ROWS;
            boolean ok = loadSaleOrgByInternalXoql(xoql, byName, byCode);
            if (!ok) {
                ok = loadSaleOrgByXoqlService(xoql, byName, byCode);
            }
            if (ok && (!byName.isEmpty() || !byCode.isEmpty())) {
                SALES_ORG_BY_NAME.clear();
                SALES_ORG_BY_CODE.clear();
                SALES_ORG_BY_NAME.putAll(byName);
                SALES_ORG_BY_CODE.putAll(byCode);
                SALES_ORG_LOADED_AT = System.currentTimeMillis();
                logger.info("MYSE-13 销售组织全量缓存加载完成: name索引=" + byName.size()
                        + ", companyCode索引=" + byCode.size());
            } else {
                SALES_ORG_LOADED_AT = System.currentTimeMillis();
                logger.error("MYSE-13 销售组织全量缓存加载失败，本轮销售组织字段将留空");
            }
        }
    }
    protected boolean loadSaleOrgByInternalXoql(String xoql, Map<String, Long> byName, Map<String, Long> byCode) {
        try {
            RkhdHttpData httpData = RkhdHttpData.newBuilder()
                    .callString("/rest/data/v2.0/query/xoql")
                    .callType("POST")
                    .formData("xoql", xoql)
                    .build();
            String respStr = RkhdHttpClient.instance().performRequest(httpData);
            if (respStr == null || respStr.trim().isEmpty()) {
                return false;
            }
            JSONObject resp = JSON.parseObject(respStr);
            JSONArray records = extractRecords(resp);
            if (records == null) {
                return false;
            }
            collectSaleOrgRecords(records, byName, byCode);
            return true;
        } catch (Exception e) {
            logger.warn("MYSE-13 内部XOQL加载销售组织失败: " + e.getMessage());
            return false;
        }
    }
    protected boolean loadSaleOrgByXoqlService(String xoql, Map<String, Long> byName, Map<String, Long> byCode) {
        try {
            QueryResult<JSONObject> qr = XoqlService.instance().query(xoql);
            if (qr == null || qr.getRecords() == null) {
                return false;
            }
            JSONArray records = new JSONArray();
            for (Object o : qr.getRecords()) {
                if (o instanceof JSONObject) {
                    records.add((JSONObject) o);
                }
            }
            collectSaleOrgRecords(records, byName, byCode);
            return true;
        } catch (Exception e) {
            logger.warn("MYSE-13 XoqlService加载销售组织失败: " + e.getMessage());
            return false;
        }
    }
    protected void collectSaleOrgRecords(JSONArray records, Map<String, Long> byName, Map<String, Long> byCode) {
        for (int i = 0; i < records.size(); i++) {
            JSONObject j = records.getJSONObject(i);
            if (j == null) {
                continue;
            }
            Long id = null;
            try {
                Object rid = j.get("id");
                if (rid != null) {
                    id = Long.parseLong(rid.toString().trim());
                }
            } catch (Exception e) {
                id = null;
            }
            if (id == null) {
                continue;
            }
            String name = trimToNull(j.getString("name"));
            if (name != null) {
                byName.put(name, id);
            }
            String companyCode = trimToNull(j.getString("companyCode__c"));
            if (companyCode != null) {
                byCode.put(companyCode, id);
            }
        }
    }
    protected Long resolveSaleOrg(String code) {
        if (code == null || code.trim().isEmpty()) {
            return null;
        }
        code = code.trim();
        ensureSaleOrgCache();
        Long id = SALES_ORG_BY_NAME.get(code);
        if (id == null) {
            id = SALES_ORG_BY_CODE.get(code);
        }
        if (id == null) {
            logger.warn("MYSE-13 未命中销售组织缓存: code=" + code
                    + "（请确认 saleorg__c 存在该 name/companyCode__c）");
        }
        return id;
    }
    protected Long resolveBusinessType(String entityApiName) {
        if (BUSI_TYPE_CACHE.containsKey(entityApiName)) {
            return BUSI_TYPE_CACHE.get(entityApiName);
        }
        Long id = null;
        try {
            RkhdHttpData httpData = RkhdHttpData.newBuilder()
                    .callString("/rest/metadata/v3.1/xobjects/" + entityApiName + "/busiTypes")
                    .callType("GET")
                    .build();
            String respStr = RkhdHttpClient.instance().performRequest(httpData);
            if (respStr != null && !respStr.trim().isEmpty()) {
                JSONObject resp = JSON.parseObject(respStr);
                JSONArray arr = null;
                if (resp.containsKey("data") && resp.get("data") instanceof JSONArray) {
                    arr = (JSONArray) resp.get("data");
                } else if (resp.containsKey("records") && resp.get("records") instanceof JSONArray) {
                    arr = (JSONArray) resp.get("records");
                } else if (resp.containsKey("data") && resp.get("data") instanceof JSONObject) {
                    JSONObject d = resp.getJSONObject("data");
                    if (d.containsKey("records") && d.get("records") instanceof JSONArray) {
                        arr = (JSONArray) d.get("records");
                    }
                }
                if (arr != null && !arr.isEmpty()) {
                    Object bid = arr.getJSONObject(0).get("id");
                    if (bid != null) {
                        id = Long.parseLong(bid.toString());
                    }
                }
            }
        } catch (Exception e) {
            logger.warn("MYSE-13 解析业务类型失败 entity=" + entityApiName + " : " + e.getMessage());
        }
        BUSI_TYPE_CACHE.put(entityApiName, id);
        return id;
    }
    protected JSONArray extractRecords(JSONObject resp) {
        return XoqlRecords.masterData(resp);
    }
    protected Integer parseInteger(String v) {
        if (v == null) {
            return null;
        }
        v = v.trim();
        if (v.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }
    protected String escape(String v) {
        if (v == null) {
            return "";
        }
        return v.replace("'", "\\'");
    }

}
