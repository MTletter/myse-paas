package other.xsy.myse.utils;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.rkhd.platform.sdk.http.RkhdHttpClient;
import com.rkhd.platform.sdk.http.RkhdHttpData;

/** 平台内部 XOQL 传输；调用方负责响应解析、日志和异常处理。 */
public final class InternalXoql {
    private InternalXoql() {
    }

    public static String request(String xoql) throws Exception {
        return request(xoql, false);
    }

    /** 单据明细查询。空响应视为空行集，调用方负责异常处理。 */
    public static JSONArray documentRows(String xoql, boolean useSimpleCode) throws Exception {
        String response = request(xoql, useSimpleCode);
        JSONArray records = response == null || response.trim().isEmpty()
                ? null : XoqlRecords.documents(JSON.parseObject(response));
        return records == null ? new JSONArray() : records;
    }

    private static String request(String xoql, boolean useSimpleCode) throws Exception {
        RkhdHttpData.Builder builder = RkhdHttpData.newBuilder()
                .callString("/rest/data/v2.0/query/xoql")
                .callType("POST");
        if (useSimpleCode) {
            builder.formData("useSimpleCode", "true");
        }
        return RkhdHttpClient.instance().performRequest(builder.formData("xoql", xoql).build());
    }
}
