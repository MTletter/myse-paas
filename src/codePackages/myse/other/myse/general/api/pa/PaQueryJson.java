package other.myse.general.api.pa;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.Map;
import java.util.function.Consumer;

final class PaQueryJson {

    private PaQueryJson() {
    }

    static String text(JSONObject row, String field) {
        Object value = row == null ? null : row.get(field);
        return value == null ? "" : value.toString().trim();
    }

    /** 按原报文顺序遍历。先处理父对象，允许填充阶段新增产品信息字段。 */
    static void visitObjects(Object node, boolean skipProductInfo, Consumer<JSONObject> visit) {
        if (node instanceof JSONObject) {
            JSONObject row = (JSONObject) node;
            visit.accept(row);
            for (Map.Entry<String, Object> field : row.entrySet()) {
                if (!skipProductInfo || !"productInfo".equals(field.getKey())) {
                    visitObjects(field.getValue(), skipProductInfo, visit);
                }
            }
        } else if (node instanceof JSONArray) {
            for (Object item : (JSONArray) node) {
                visitObjects(item, skipProductInfo, visit);
            }
        }
    }
}
