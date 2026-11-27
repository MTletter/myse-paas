package other.xsy.myse.utils;

import com.rkhd.platform.sdk.http.RkhdHttpClient;
import com.rkhd.platform.sdk.http.RkhdHttpData;

/** 平台内部 XOQL 传输；调用方负责响应解析、日志和异常处理。 */
public final class InternalXoql {
    private InternalXoql() {
    }

    public static String request(String xoql) throws Exception {
        RkhdHttpData data = RkhdHttpData.newBuilder()
                .callString("/rest/data/v2.0/query/xoql")
                .callType("POST")
                .formData("xoql", xoql)
                .build();
        return RkhdHttpClient.instance().performRequest(data);
    }
}
