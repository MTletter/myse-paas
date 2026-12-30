package other.xsy.myse.utils;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 内部 XOQL 响应读取。各入口保留历史响应范围及节点优先级。 */
public final class XoqlRecords {
    private XoqlRecords() {
    }

    public static JSONObject first(JSONArray rows) {
        return rows == null || rows.isEmpty() ? null : rows.getJSONObject(0);
    }

    public static List<JSONObject> asList(JSONArray rows) {
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyList();
        }
        List<JSONObject> records = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            records.add(rows.getJSONObject(i));
        }
        return records;
    }

    /** 订单出站：顶层 records 优先，只接受数组。 */
    public static JSONArray arrays(JSONObject response) {
        if (response == null) {
            return null;
        }
        Object records = response.get("records");
        if (records instanceof JSONArray) {
            return (JSONArray) records;
        }
        Object data = response.get("data");
        return data instanceof JSONObject ? array(((JSONObject) data).get("records")) : null;
    }

    /** 主数据：顶层 records 优先，额外兼容 data 本身为数组。 */
    public static JSONArray masterData(JSONObject response) {
        JSONArray records = arrays(response);
        if (records != null) {
            return records;
        }
        return response == null ? null : array(response.get("data"));
    }

    /** SAP 单据入站：data 优先，兼容单条 records 对象。 */
    public static JSONArray documents(JSONObject response) {
        if (response == null) {
            return null;
        }
        Object data = response.get("data");
        if (data instanceof JSONArray) {
            return (JSONArray) data;
        }
        if (data instanceof JSONObject) {
            JSONArray records = objectOrArray(((JSONObject) data).get("records"));
            if (records != null) {
                return records;
            }
        }
        return objectOrArray(response.get("records"));
    }

    private static JSONArray array(Object value) {
        return value instanceof JSONArray ? (JSONArray) value : null;
    }

    private static JSONArray objectOrArray(Object value) {
        if (value instanceof JSONObject) {
            JSONArray records = new JSONArray();
            records.add(value);
            return records;
        }
        return array(value);
    }
}
