package other.xsy.myse.utils;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** SAP 单据外层包装。业务字段和单据处理顺序由各接口负责。 */
public final class SapEnvelope {
    private static final Logger logger = LoggerFactory.getLogger();

    private SapEnvelope() {
    }

    public static List<JSONObject> containers(JSONObject root, String tag) {
        return containers(root, JsonValues.getItems(root, "T_OUTPUT"), tag);
    }

    public static List<JSONObject> containers(JSONObject root, JSONArray items, String tag) {
        if (items == null || items.isEmpty()) {
            return Collections.singletonList(root);
        }
        List<JSONObject> containers = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (item == null) {
                logger.warn(tag + " T_OUTPUT 第 " + i + " 条为空，跳过");
            } else {
                containers.add(item);
            }
        }
        logger.info(tag + " 报文格式: T_OUTPUT 批量包装, 单据数=" + containers.size());
        return containers;
    }

    /** MYSE-16/17 保留首单顶层字段，兼容旧版单条调用方。 */
    public static String response(String tag, String numberLabel, JSONArray results, List<String> errors) {
        if (results.isEmpty()) {
            return HttpUtil.fail("PARAM_ERROR", numberLabel + "(E_DOCNUMBER)不能为空").toJSONString();
        }
        JSONObject data = new JSONObject();
        JSONObject first = results.getJSONObject(0);
        if (first != null) {
            data.putAll(first);
        }
        data.put("total", results.size());
        data.put("results", results);
        if (errors != null && !errors.isEmpty()) {
            data.put("errors", errors);
            logger.error(tag + " 批量落库存在失败 " + errors.size() + " 条: " + errors);
        }
        logger.info(tag + " 批量处理完成: 单据数=" + results.size()
                + (errors == null ? "" : ", 失败=" + errors.size()));
        return HttpUtil.success(data).toJSONString();
    }
}
