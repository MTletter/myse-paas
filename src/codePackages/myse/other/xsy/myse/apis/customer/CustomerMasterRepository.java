package other.xsy.myse.apis.customer;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.api.annotations.*;
import com.rkhd.platform.sdk.http.RkhdHttpClient;
import com.rkhd.platform.sdk.http.RkhdHttpData;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.service.XoqlService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import other.xsy.myse.apis.*;

/** 查询和关联预取；保持原接口处理顺序与异常规则。 */
final class CustomerMasterRepository extends CustomerMasterSupport {
    private final CustomerMasterService context;

    CustomerMasterRepository(CustomerMasterService context) {
        this.context = context;
    }

    Map<String, Long> findAccountIdsByKunnrs(List<String> kunnrs) {
        Map<String, Long> map = new HashMap<>();
        if (kunnrs == null || kunnrs.isEmpty()) {
            return map;
        }
        StringBuilder in = new StringBuilder();
        for (String k : kunnrs) {
            if (in.length() > 0) {
                in.append(",");
            }
            in.append("'").append(escape(k)).append("'");
        }
        String xoql = "SELECT id, kunnr__c FROM account WHERE kunnr__c IN (" + in + ")";
        try {
            QueryResult<JSONObject> qr = XoqlService.instance().query(xoql);
            if (qr != null && qr.getRecords() != null) {
                for (Object o : qr.getRecords()) {
                    if (o instanceof JSONObject) {
                        JSONObject j = (JSONObject) o;
                        Object id = j.get("id");
                        Object k = j.get("kunnr__c");
                        if (id != null && k != null) {
                            map.put(k.toString().trim(), Long.parseLong(id.toString()));
                        }
                    }
                }
            }
        } catch (Exception e) {
            logger.warn("MYSE-13 批量反查账户失败，将全部按新建处理: " + e.getMessage());
        }
        return map;
    }

    Map<Long, List<Long>> querySubIdsByAccountIds(String api, List<Long> accountIds) {
        Map<Long, List<Long>> map = new HashMap<>();
        if (accountIds == null || accountIds.isEmpty()) {
            return map;
        }
        StringBuilder in = new StringBuilder();
        for (Long id : accountIds) {
            if (in.length() > 0) {
                in.append(",");
            }
            in.append(id);
        }
        String xoql = "SELECT id, purchaseId__c FROM " + api + " WHERE purchaseId__c IN (" + in + ")";
        try {
            RkhdHttpData httpData = RkhdHttpData.newBuilder()
                    .callString("/rest/data/v2.0/query/xoql")
                    .callType("POST")
                    .formData("xoql", xoql)
                    .build();
            String respStr = RkhdHttpClient.instance().performRequest(httpData);
            if (respStr != null && !respStr.trim().isEmpty()) {
                JSONObject resp = JSON.parseObject(respStr);
                JSONArray records = extractRecords(resp);
                if (records != null) {
                    for (int i = 0; i < records.size(); i++) {
                        JSONObject j = records.getJSONObject(i);
                        Object id = j.get("id");
                        Object pid = j.get("purchaseId__c");
                        if (id != null && pid != null) {
                            Long aid = Long.parseLong(pid.toString());
                            List<Long> l = map.get(aid);
                            if (l == null) {
                                l = new ArrayList<>();
                                map.put(aid, l);
                            }
                            l.add(Long.parseLong(id.toString()));
                        }
                    }
                }
            }
        } catch (Exception e) {
            logger.warn("MYSE-13 批量查询旧子记录失败 api=" + api + " : " + e.getMessage());
        }
        return map;
    }

    Map<String, List<Long>> queryExistingShipToParties(List<Long> accountIds) {
        Map<String, List<Long>> map = new LinkedHashMap<>();
        if (accountIds == null || accountIds.isEmpty()) {
            return map;
        }
        StringBuilder in = new StringBuilder();
        for (Long id : accountIds) {
            if (in.length() > 0) {
                in.append(",");
            }
            in.append(id);
        }
        String xoql = "SELECT id, purchaseId__c, kunnr__c FROM shipToParty__c"
                + " WHERE purchaseId__c IN (" + in + ")";
        try {
            RkhdHttpData httpData = RkhdHttpData.newBuilder()
                    .callString("/rest/data/v2.0/query/xoql")
                    .callType("POST")
                    .formData("xoql", xoql)
                    .build();
            String respStr = RkhdHttpClient.instance().performRequest(httpData);
            if (respStr != null && !respStr.trim().isEmpty()) {
                JSONObject resp = JSON.parseObject(respStr);
                JSONArray records = extractRecords(resp);
                if (records != null) {
                    for (int i = 0; i < records.size(); i++) {
                        JSONObject j = records.getJSONObject(i);
                        Object id = j.get("id");
                        Object pid = j.get("purchaseId__c");
                        if (id == null || pid == null) {
                            continue;
                        }
                        Object kn = j.get("kunnr__c");
                        String kunnr = (kn == null) ? "" : kn.toString().trim();
                        if (kunnr.isEmpty()) {
                            // 无唯一标识的历史数据：不参与匹配，也不自动标记删除（避免误伤人工数据）
                            logger.warn("MYSE-13 已有发货地址缺少 kunnr__c，不参与匹配 id=" + id);
                            continue;
                        }
                        String key = pid.toString().trim() + "#" + kunnr;
                        List<Long> l = map.get(key);
                        if (l == null) {
                            l = new ArrayList<>();
                            map.put(key, l);
                        }
                        l.add(Long.parseLong(id.toString()));
                    }
                }
            }
        } catch (Exception e) {
            logger.warn("MYSE-13 预查已有发货地址失败: " + e.getMessage());
        }
        // 升序：首条作为更新目标，其余为历史重复（由 buildShipToParties 收集标记删除）
        for (List<Long> l : map.values()) {
            Collections.sort(l);
        }
        logger.info("MYSE-13 已有发货地址唯一键数=" + map.size());
        return map;
    }
}
