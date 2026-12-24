package other.myse.general.api;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONException;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.api.annotations.RequestMethod;
import com.rkhd.platform.sdk.api.annotations.RestApi;
import com.rkhd.platform.sdk.api.annotations.RestBeanParam;
import com.rkhd.platform.sdk.api.annotations.RestMapping;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.service.XoqlService;
import other.myse.general.utils.PermissionChangeGuard;
import other.myse.general.utils.XoqlHelper;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

/**
 * 单据全局搜索，按客户范围、交易实体及单据编号包含关键字查询五个对象。
 * 入参 accounts 中每个元素包含 accountId 和 entity 选项值数组。
 * 成功响应兼容原 XOSL 的 code/msg/data 及 attributes.type。
 */
@RestApi(baseUrl = "/general")
public class GlobalSearchApi {
    private static final Logger logger = LoggerFactory.getLogger();
    private static final String TAG = "GlobalSearch";
    private static final int OBJECT_LIMIT = 200;

    @RestMapping(value = "/global/search", method = RequestMethod.POST)
    public String execute(@RestBeanParam(name = "json") String body) {
        String response = handleExecute(body);
        logger.info("GlobalSearchApi.execute 出参: " + response);
        return response;
    }

    private String handleExecute(String body) {
        try {
            String guard = PermissionChangeGuard.checkPermissionChanged(TAG);
            if (guard != null) {
                JSONObject error = JSON.parseObject(guard);
                return response(403, error.getString("errorMessage"), new JSONArray())
                        .fluentPut("errorCode", error.getString("errorCode")).toJSONString();
            }

            JSONObject request;
            try {
                request = body == null ? null : JSON.parseObject(body);
            } catch (JSONException e) {
                return response(400, "请求体必须为 JSON 对象", new JSONArray()).toJSONString();
            }
            String keyword = request == null ? null : request.getString("keyword");
            if (keyword == null || keyword.trim().isEmpty()) {
                return response(400, "keyword 不能为空", new JSONArray()).toJSONString();
            }
            Map<Long, Set<Long>> accounts;
            try {
                accounts = parseAccounts(request.get("accounts"));
            } catch (IllegalArgumentException e) {
                return response(400, e.getMessage(), new JSONArray()).toJSONString();
            }

            keyword = keyword.trim();
            logger.info(TAG + " 入参 keyword=" + keyword + ", accounts=" + accounts);
            String pattern = escapeLike(keyword);
            JSONArray data = new JSONArray();
            search(data, "quote__c", "quoteNumberAutoGenerate__c", "purchaserId__c", "purchaserId__c", accounts, pattern);
            search(data, "order__c", "orderNumberAutoGenerate__c", "purchaseId__c", "purchaseId__c", accounts, pattern);
            search(data, "delivery__c", "name", "purchaseId__c", "purchaseId__c", accounts, pattern);
            search(data, "specialOrderApplication__c", "name", "purchaserId__c", "purchaserId__c", accounts, pattern);
            // 模型中的字段为 purchaserId__c，出参沿用原 XOSL 请求的 purchaserID__c。
            search(data, "proformaInvoice__c", "name", "purchaserId__c", "purchaserID__c", accounts, pattern);

            JSONObject result = response(200, "success", data);
            logger.info(TAG + " 出参条数=" + data.size());
            return result.toJSONString();
        } catch (Exception e) {
            logger.error(TAG + " 搜索失败", e);
            return response(500, "单据搜索失败，请联系管理员", new JSONArray()).toJSONString();
        }
    }

    private void search(JSONArray data, String object, String numberField, String accountField,
                        String responseAccountField, Map<Long, Set<Long>> accounts, String pattern) throws Exception {
        String sql = "SELECT id, " + numberField + ", transEntity__c, " + accountField
                + " FROM " + object + " WHERE " + accountEntityCondition(accountField, accounts)
                + " AND " + numberField + " LIKE '%" + pattern + "%'"
                + " ORDER BY id DESC LIMIT " + OBJECT_LIMIT;
        logger.info(TAG + " SQL: " + sql);
        QueryResult<JSONObject> result = XoqlService.instance().query(sql);
        if (result == null || !Boolean.TRUE.equals(result.getSuccess()) || result.getRecords() == null) {
            throw new IllegalStateException(object + " 查询失败: "
                    + (result == null ? "无返回" : result.getErrorMessage()));
        }
        for (JSONObject row : result.getRecords()) {
            JSONObject item = new JSONObject();
            item.put("attributes", new JSONObject().fluentPut("type", object));
            item.put("id", row.getLong("id"));
            item.put(numberField, row.get(numberField));
            item.put("transEntity__c", row.get("transEntity__c"));
            item.put(responseAccountField, row.get(accountField));
            data.add(item);
        }
        logger.info(TAG + " 查询 " + object + " 返回=" + result.getRecords().size());
    }

    private Map<Long, Set<Long>> parseAccounts(Object raw) {
        if (!(raw instanceof JSONArray) || ((JSONArray) raw).isEmpty()) {
            throw new IllegalArgumentException("accounts 必须为非空数组");
        }
        Map<Long, Set<Long>> accounts = new LinkedHashMap<>();
        for (Object value : (JSONArray) raw) {
            if (!(value instanceof JSONObject)) {
                throw new IllegalArgumentException("accounts 中的元素必须为 JSON 对象");
            }
            JSONObject account = (JSONObject) value;
            long accountId = parsePositiveId(account.get("accountId"), "accountId");
            Object entities = account.get("entity");
            if (!(entities instanceof JSONArray) || ((JSONArray) entities).isEmpty()) {
                throw new IllegalArgumentException("账户 " + accountId + " 的 entity 必须为非空数组");
            }
            Set<Long> codes = accounts.computeIfAbsent(accountId, id -> new LinkedHashSet<>());
            for (Object entity : (JSONArray) entities) {
                codes.add(parsePositiveId(entity, "entity"));
            }
        }
        return accounts;
    }

    private long parsePositiveId(Object value, String field) {
        if (value != null && value.toString().matches("[0-9]+")) {
            try {
                long id = Long.parseLong(value.toString());
                if (id > 0) {
                    return id;
                }
            } catch (NumberFormatException ignored) {
                // 超过 Long 取值范围，按无效参数处理。
            }
        }
        throw new IllegalArgumentException(field + " 必须为有效的正整数");
    }

    /** 每个客户及其交易实体构成一个条件，同级条件以 OR 连接。 */
    private String accountEntityCondition(String accountField, Map<Long, Set<Long>> accounts) {
        StringJoiner conditions = new StringJoiner(" OR ", "(", ")");
        for (Map.Entry<Long, Set<Long>> account : accounts.entrySet()) {
            conditions.add("(" + accountField + " = " + account.getKey()
                    + " AND entity__c IN (" + XoqlHelper.joinLongs(account.getValue()) + "))");
        }
        return conditions.toString();
    }

    private String escapeLike(String keyword) {
        return keyword.replace("\\", "\\\\").replace("'", "''")
                .replace("%", "\\%").replace("_", "\\_");
    }

    private JSONObject response(int code, String msg, JSONArray data) {
        JSONObject result = new JSONObject();
        result.put("code", code);
        result.put("msg", msg);
        result.put("data", data);
        return result;
    }
}
