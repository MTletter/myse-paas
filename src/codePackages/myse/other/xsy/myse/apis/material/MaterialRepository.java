package other.xsy.myse.apis.material;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.service.XoqlService;
import com.rkhd.platform.sdk.http.RkhdHttpClient;
import com.rkhd.platform.sdk.http.RkhdHttpData;
import static other.xsy.myse.utils.JsonValues.asLongValue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import other.xsy.myse.apis.*;

/** 查询和关联预取；保持原接口处理顺序与异常规则。 */
final class MaterialRepository extends MaterialSupport {
    private final MaterialService context;

    MaterialRepository(MaterialService context) {
        this.context = context;
    }

    Map<String, Long> queryExistingProductOrgs(Long productId) {
        Map<String, Long> map = new HashMap<String, Long>();
        Map<String, Long> dupCount = new HashMap<String, Long>();
        // 注意加 LIMIT：平台单次响应上限 300（不带 LIMIT 只有 100），超出会静默截断
        String xoql = "SELECT id, product__c, salesOrg__c, disChannel__c FROM productOrg__c"
                + " WHERE product__c = " + productId + " LIMIT 0, 1000";
        logger.debug(TAG + " 内部XOQL(查已有产品组织): " + xoql);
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
                        if (j == null) {
                            continue;
                        }
                        Long id = asLongValue(j.get("id"));
                        if (id == null) {
                            continue;
                        }
                        Long salesOrgId = asLongValue(j.get("salesOrg__c"));
                        Integer channel = normalizeDisChannel(j.get("disChannel__c"));
                        String key = productOrgKey(productId, salesOrgId, channel);
                        Long exist = map.get(key);
                        if (exist == null) {
                            map.put(key, id);
                        } else {
                            dupCount.put(key, (dupCount.get(key) == null ? 1L : dupCount.get(key)) + 1L);
                            if (id < exist) {
                                // 取 id 最小的做更新目标
                                map.put(key, id);
                            }
                        }
                    }
                } else {
                    logger.warn(TAG + " 内部XOQL响应缺少 records 字段 productId=" + productId);
                }
            }
        } catch (Exception e) {
            logger.warn(TAG + " 内部XOQL查询已有产品组织失败 productId=" + productId + " : " + e.getMessage());
        }
        for (Map.Entry<String, Long> e : dupCount.entrySet()) {
            logger.warn(TAG + " 已有产品组织存在重复唯一键(产品+销售组织+渠道)，取 id 最小的一条更新，其余不动: key="
                    + e.getKey() + " 重复=" + e.getValue());
        }
        return map;
    }

    Map<String, Long> querySaleOrgIdsByNames(Set<String> names) {
        Map<String, Long> map = new HashMap<>();
        if (names == null || names.isEmpty()) {
            return map;
        }
        List<String> nameList = new ArrayList<>(names);
        for (int from = 0; from < nameList.size(); from += 100) {
            List<String> part = nameList.subList(from, Math.min(from + 100, nameList.size()));
            StringBuilder inClause = new StringBuilder();
            for (String name : part) {
                if (inClause.length() > 0) {
                    inClause.append(",");
                }
                inClause.append("'").append(name.replace("'", "''")).append("'");
            }
            String xoql = "SELECT id, name FROM saleorg__c WHERE name IN (" + inClause + ")";
            logger.debug(TAG + " SQL: " + xoql);
            try {
                QueryResult<JSONObject> qr = XoqlService.instance().query(xoql);
                if (qr != null && qr.getRecords() != null) {
                    for (JSONObject record : qr.getRecords()) {
                        if (record == null) {
                            continue;
                        }
                        Object id = record.get("id");
                        Object name = record.get("name");
                        if (id != null && name != null) {
                            map.put(name.toString(), Long.parseLong(id.toString()));
                        }
                    }
                }
                logger.info(TAG + " 销售组织预查询: 入参=" + part.size() + " 命中=" + map.size());
            } catch (Exception e) {
                logger.warn(TAG + " 批量反查销售组织失败: " + e.getMessage());
            }
        }
        return map;
    }

    Map<String, Long> queryProductIdsByCodes(Set<String> materialNos) {
        Map<String, Long> map = new HashMap<>();
        if (materialNos == null || materialNos.isEmpty()) {
            return map;
        }
        List<String> codeList = new ArrayList<>(materialNos);
        for (int from = 0; from < codeList.size(); from += 100) {
            List<String> part = codeList.subList(from, Math.min(from + 100, codeList.size()));
            StringBuilder inClause = new StringBuilder();
            for (String code : part) {
                if (inClause.length() > 0) {
                    inClause.append(",");
                }
                inClause.append("'").append(code.replace("'", "''")).append("'");
            }
            String xoql = "SELECT id, productCode__c FROM product WHERE productCode__c IN (" + inClause + ")";
            logger.debug(TAG + " SQL: " + xoql);
            try {
                QueryResult<JSONObject> qr = XoqlService.instance().query(xoql);
                if (qr != null && qr.getRecords() != null) {
                    for (JSONObject record : qr.getRecords()) {
                        if (record == null) {
                            continue;
                        }
                        Object id = record.get("id");
                        Object code = record.get("productCode__c");
                        if (id != null && code != null) {
                            map.put(code.toString(), Long.parseLong(id.toString()));
                        }
                    }
                }
                logger.info(TAG + " 产品预查询: 入参=" + part.size() + " 命中=" + map.size());
            } catch (Exception e) {
                logger.warn(TAG + " 批量反查产品失败: " + e.getMessage());
            }
        }
        return map;
    }
}
