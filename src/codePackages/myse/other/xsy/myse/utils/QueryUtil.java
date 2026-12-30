package other.xsy.myse.utils;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.exception.ScriptBusinessException;
import com.rkhd.platform.sdk.http.RkhdHttpClient;
import com.rkhd.platform.sdk.http.RkhdHttpData;
import com.rkhd.platform.sdk.http.handler.ResponseBodyHandlers;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;

import java.util.HashMap;
import java.util.Map;

/** 选项集描述。一次读取同时构造 apiKey → 值和取值 → 标签，作用域仅限本次请求。 */
public class QueryUtil {
    private static final Logger logger = LoggerFactory.getLogger();

    public static final class Picklists {
        private final Map<String, Map<String, Integer>> values = new HashMap<>();
        private final Map<String, Map<Integer, String>> labels = new HashMap<>();

        private Picklists() {
        }

        public Map<String, Integer> values(String field) {
            return values.get(field);
        }

        public Map<Integer, String> labels(String field) {
            return labels.get(field);
        }

        private void add(JSONObject field) {
            String type = field.getString("type");
            if (!"picklist".equals(type) && !"multipicklist".equals(type)) {
                return;
            }
            JSONArray options = field.getJSONArray("picklist".equals(type) ? "selectitem" : "checkitem");
            Map<String, Integer> byKey = new HashMap<>();
            Map<Integer, String> byValue = new HashMap<>();
            for (Object value : options) {
                JSONObject option = (JSONObject) value;
                Integer code = option.getInteger("value");
                byKey.put(option.getString("apiKey"), code);
                byValue.put(code, option.getString("label"));
            }
            String name = field.getString("apiKey");
            values.put(name, byKey);
            labels.put(name, byValue);
        }
    }

    public static Picklists picklists(String apiKey) throws ScriptBusinessException {
        try {
            Picklists result = new Picklists();
            for (Object field : queryFields(apiKey)) {
                result.add((JSONObject) field);
            }
            return result;
        } catch (Exception e) {
            logger.error("读取选项集失败 apiKey=" + apiKey, e);
            throw new ScriptBusinessException(e);
        }
    }

    public static Map<String, Map<String, Integer>> getPicklistDescriptionApiKeyToValue(String apiKey)
            throws ScriptBusinessException {
        return picklists(apiKey).values;
    }

    public static Map<String, Map<Integer, String>> getPicklistDescriptionValueToLabel(String apiKey)
            throws ScriptBusinessException {
        return picklists(apiKey).labels;
    }

    /** 调用描述接口，取 data.fields；非 200 抛业务异常。 */
    private static JSONArray queryFields(String apiKey) throws Exception {
        RkhdHttpData data = RkhdHttpData.newBuilder()
                .callType("GET")
                .callString("/rest/data/v2.0/xobjects/" + apiKey + "/description")
                .build();
        JSONObject result = RkhdHttpClient.instance().execute(data, ResponseBodyHandlers.ofJSON());
        if (result.getInteger("code") == null || 200 != result.getInteger("code")) {
            throw new ScriptBusinessException(result.getString("msg"));
        }
        return result.getJSONObject("data").getJSONArray("fields");
    }

    private QueryUtil() {
    }
}
