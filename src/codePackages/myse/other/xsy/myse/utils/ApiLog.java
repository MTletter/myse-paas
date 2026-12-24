package other.xsy.myse.utils;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import java.util.function.Supplier;

/** 接口边界日志：标识、定位字段、完整响应及耗时。 */
public final class ApiLog {
    private static final Logger logger = LoggerFactory.getLogger();
    private static final String[] KEYS = {"id", "quoteId", "orderId", "accountId", "dnNumber", "invNumber",
            "E_DOCNUMBER", "E_ACTCODE", "code", "success", "action", "total", "RETURNCODE", "message", "error", "errorMessage", "TYPE", "MSG", "MESSAGE", "ID", "NUMBER"};

    private ApiLog() {
    }

    public static String invoke(String tag, String body, Supplier<String> action) {
        long start = System.nanoTime();
        String trace = Long.toHexString(start);
        logger.info(tag + " 请求开始 trace=" + trace + " " + summary(body));
        try {
            String result = action.get();
            logger.info(tag + " 请求结束 trace=" + trace + " elapsedMs="
                    + (System.nanoTime() - start) / 1000000L + " " + summary(result)
                    + " 出参: " + result);
            return result;
        } catch (RuntimeException e) {
            logger.error(tag + " 请求异常 trace=" + trace + " elapsedMs="
                    + (System.nanoTime() - start) / 1000000L, e);
            throw e;
        }
    }

    /** 摘要失败不影响业务；大文本只记长度，避免为日志解析大型报文。 */
    public static String summary(Object value) {
        try {
            if (value == null) {
                return "null";
            }
            if (value instanceof String) {
                String text = (String) value;
                if (text.length() > 131072) {
                    return "textLength=" + text.length();
                }
                value = JSON.parse(text);
            }
            if (value instanceof JSONArray) {
                return "count=" + ((JSONArray) value).size();
            }
            if (!(value instanceof JSONObject)) {
                return "type=" + value.getClass().getSimpleName();
            }
            JSONObject source = (JSONObject) value;
            JSONObject result = new JSONObject(true);
            for (String key : KEYS) {
                Object item = source.get(key);
                if (item instanceof String || item instanceof Number || item instanceof Boolean) {
                    String text = item.toString();
                    result.put(key, text.length() > 200 ? text.substring(0, 200) + "..." : item);
                }
            }
            for (String key : source.keySet()) {
                Object item = source.get(key);
                if (item instanceof JSONArray) {
                    result.put(key + "Count", ((JSONArray) item).size());
                } else if (item instanceof JSONObject) {
                    JSONObject node = (JSONObject) item;
                    Object rows = node.get("item");
                    if (rows != null) {
                        result.put(key + "Count", rows instanceof JSONArray ? ((JSONArray) rows).size() : 1);
                    }
                    if ("data".equals(key) || "RETURN".equals(key)) {
                        result.put(key, summary(node));
                        if ("RETURN".equals(key) && node.get("item") instanceof JSONObject) {
                            result.put("sapResult", summary(node.getJSONObject("item")));
                        }
                    }
                }
            }
            return result.toJSONString();
        } catch (Exception ignored) {
            return "summaryUnavailable";
        }
    }
}
