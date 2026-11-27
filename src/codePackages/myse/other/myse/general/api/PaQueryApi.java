package other.myse.general.api;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.api.annotations.RequestMethod;
import com.rkhd.platform.sdk.api.annotations.RestApi;
import com.rkhd.platform.sdk.api.annotations.RestBeanParam;
import com.rkhd.platform.sdk.api.annotations.RestMapping;
import com.rkhd.platform.sdk.http.RkhdHttpClient;
import com.rkhd.platform.sdk.http.RkhdHttpData;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import other.myse.general.api.pa.PaQueryEnricher;
import other.myse.general.utils.HttpUtil;
import other.myse.general.utils.PermissionChangeGuard;

/** P&A 价格货期查询。Myse01 返回价格和货期，CRM 补充产品及发运地点信息。 */
@RestApi(baseUrl = "/general")
public class PaQueryApi {

    private static final Logger logger = LoggerFactory.getLogger();
    private static final String MYSE01_PATH = "/rest/data/v2.0/scripts/api/myse/pa/query";

    @RestMapping(value = "/product/pa-query", method = RequestMethod.POST)
    public String execute(@RestBeanParam(name = "json") String body) {
        long startAt = System.currentTimeMillis();
        String response = query(body, startAt);
        logger.info("PaQuery 返回, costMs=" + elapsedMs(startAt) + ", response=" + response);
        return response;
    }

    private String query(String body, long startAt) {
        try {
            String permissionError = PermissionChangeGuard.checkPermissionChanged("PaQueryApi");
            if (permissionError != null) {
                return permissionError;
            }
            if (body == null || body.trim().isEmpty()) {
                return HttpUtil.fail("PARAM_EMPTY", "请求体不能为空").toJSONString();
            }
            JSONObject request = JSON.parseObject(body);

            String response = callMyse01(body);
            if (response == null || response.trim().isEmpty()) {
                return HttpUtil.fail("MYSE01_NO_RESPONSE", "调用 pa/query 无返回").toJSONString();
            }

            JSONObject sapResult;
            try {
                sapResult = JSON.parseObject(response);
            } catch (Exception e) {
                logger.error("PaQuery Myse01 返回解析失败, responseLength=" + response.length(), e);
                return HttpUtil.fail("MYSE01_PARSE_ERROR", "pa/query 返回解析失败: " + e.getMessage()).toJSONString();
            }

            // SAP 业务失败直接透传，只有其余响应才查询 CRM。
            JSONObject result = sapResult == null ? null : sapResult.getJSONObject("RESULT");
            if (result != null && !"S".equals(result.getString("RETURNCODE"))) {
                logger.error("PaQuery Myse01 业务失败, returnCode=" + result.getString("RETURNCODE")
                        + ", message=" + result.getString("MESSAGE") + ", costMs=" + elapsedMs(startAt));
                return sapResult.toJSONString();
            }

            new PaQueryEnricher().enrich(sapResult, request);
            return sapResult.toJSONString();
        } catch (Exception e) {
            logger.error("PaQuery 处理异常, costMs=" + elapsedMs(startAt), e);
            return HttpUtil.fail("INTERNAL_ERROR", e.getMessage()).toJSONString();
        }
    }

    private String callMyse01(String body) {
        long startAt = System.currentTimeMillis();
        try {
            RkhdHttpData request = RkhdHttpData.newBuilder()
                    .callString(MYSE01_PATH)
                    .callType("POST")
                    .body(body)
                    .build();
            String response = RkhdHttpClient.instance().performRequest(request);
            if (response == null || response.trim().isEmpty()) {
                logger.error("PaQuery Myse01 无返回, costMs=" + elapsedMs(startAt));
            } else {
                logger.info("PaQuery Myse01 返回, responseLength=" + response.length() + ", costMs=" + elapsedMs(startAt));
            }
            return response;
        } catch (Exception e) {
            logger.error("PaQuery 调用 Myse01 异常, costMs=" + elapsedMs(startAt), e);
            return null;
        }
    }

    private static long elapsedMs(long startAt) {
        return System.currentTimeMillis() - startAt;
    }
}
