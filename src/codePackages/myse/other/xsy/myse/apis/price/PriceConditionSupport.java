package other.xsy.myse.apis.price;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import other.xsy.myse.utils.EntityTypes;

import java.util.HashMap;
import java.util.Map;

/** 本领域配置、处理状态和共用取值方法。 */
abstract class PriceConditionSupport {

    protected static final Logger logger = LoggerFactory.getLogger();
    protected static final String TAG = "MYSE-12";
    protected static final int WRITE_BATCH_SIZE = 200;
    protected static final int QUERY_BATCH_SIZE = 100;
    protected static final Long PRICE_BUSI_TYPE ;

    static {
        EntityTypes types = new EntityTypes();
        PRICE_BUSI_TYPE = types.required("PRICE_BUSI_TYPE");
    }

    protected static final Map<String, Integer> COND_TABLE_OPTION_MAP = new HashMap<>();
    static {
        COND_TABLE_OPTION_MAP.put("504", 1);
        COND_TABLE_OPTION_MAP.put("521", 2);
    }

    protected String priceKey(Long productId, Integer condTableCode) {
        return productId + "|" + condTableCode;
    }

    protected Integer toCondTableCode(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            return a.isEmpty() ? null : toCondTableCode(a.get(0));
        }
        if (v instanceof Number) {
            return ((Number) v).intValue();
        }
        if (v instanceof JSONObject) {
            JSONObject j = (JSONObject) v;
            Object inner = j.get("value");
            if (inner == null) {
                inner = j.get("id");
            }
            return inner == null ? null : toCondTableCode(inner);
        }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()) {
            return null;
        }
        Integer code = COND_TABLE_OPTION_MAP.get(s);
        if (code != null) {
            return code;
        }
        try {
            return Integer.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    protected static class ExistingPrice {
        Long id;
        long updatedAt;
        final Long productId;
        final Integer condTableCode;
        int dupCount;
        ExistingPrice(Long id, long updatedAt, Long productId, Integer condTableCode) {
            this.id = id;
            this.updatedAt = updatedAt;
            this.productId = productId;
            this.condTableCode = condTableCode;
        }
    }
}
