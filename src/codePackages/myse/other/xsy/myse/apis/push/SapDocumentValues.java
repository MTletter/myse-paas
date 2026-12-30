package other.xsy.myse.apis.push;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import other.xsy.myse.utils.JsonValues;

import java.text.SimpleDateFormat;
import java.util.Date;

/** 报价和订单的 SAP 取值规则。保留旧报文的字面量 null 和多种日期格式。 */
public final class SapDocumentValues {
    private static final String[] DATE_PATTERNS = {"yyyyMMdd", "yyyy-MM-dd", "yyyyMMddHHmmss",
            "yyyy-MM-dd HH:mm:ss", "yyyy/MM/dd", "yyyyMMddHHmm", "yyyy-MM-dd'T'HH:mm:ss"};

    private SapDocumentValues() {
    }

    public static String trimToNull(String value) {
        String text = JsonValues.trimToNull(value);
        return "null".equalsIgnoreCase(text) ? null : text;
    }

    public static String text(JSONObject source, String key) {
        return source == null ? null : trimToNull(source.getString(key));
    }

    public static Double decimal(JSONObject row, String field, String tag) {
        return JsonValues.parseDouble(row.getString(field), tag + " ");
    }

    public static Long quantity(JSONObject row, String field, String tag) {
        Double value = decimal(row, field, tag);
        return value == null ? null : value.longValue();
    }

    public static String projectName(JSONObject header) {
        String name = text(header, "PROJECTNAME");
        return name != null ? name : text(header, "CASENAME");
    }

    public static String itemCustomerCode(JSONObject item) {
        String code = text(item, "CUSTOMERID");
        return code != null ? code : text(item, "ITEMCUSTOMERID");
    }

    public static String normalizeKunnr(String s) {
        if (s == null) {
            return null;
        }
        String v = s.trim();
        if (v.isEmpty()) {
            return null;
        }
        try {
            return String.valueOf(Long.parseLong(v));
        } catch (NumberFormatException e) {
            return v;
        }
    }
    /** SAP 日期（yyyyMMdd / yyyy-MM-dd / yyyyMMddHHmmss 等）→ 毫秒时间戳 */
    public static Long parseDate(Object v) {
        String s = trimToNull(String.valueOf(v));
        if (s == null) {
            return null;
        }
        for (String p : DATE_PATTERNS) {
            try {
                SimpleDateFormat sdf = new SimpleDateFormat(p);
                sdf.setLenient(false);
                return sdf.parse(s).getTime();
            } catch (Exception ignore) {
                // 换下一个格式
            }
        }
        // 兜底：纯数字（已是毫秒/秒级时间戳）
        if (s.matches("\\d{10,13}")) {
            try {
                long n = Long.parseLong(s);
                return s.length() <= 10 ? n * 1000L : n;
            } catch (Exception ignore) {
                return null;
            }
        }
        return null;
    }

    /** XOQL 返回的日期字段 → 毫秒时间戳（兼容 {"time":...} / 字符串 / 数字） */
    public static Long extractTs(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof Number) {
            return ((Number) o).longValue();
        }
        if (o instanceof JSONObject) {
            Object t = ((JSONObject) o).get("time");
            if (t == null) {
                t = ((JSONObject) o).get("value");
            }
            return t == null ? null : extractTs(t);
        }
        if (o instanceof JSONArray && !((JSONArray) o).isEmpty()) {
            return extractTs(((JSONArray) o).get(0));
        }
        return parseDate(o);
    }

    /** 时间戳 → yyyy-MM-dd */
    public static String formatDate(Long ts) {
        if (ts == null) {
            return null;
        }
        return new SimpleDateFormat("yyyy-MM-dd").format(new Date(ts));
    }

    public static String buildAddress(JSONObject row) {
        return buildAddress(row, itemCustomerCode(row));
    }

    public static String buildAddress(JSONObject row, String customerCode) {
        if (row == null) {
            return null;
        }
        StringBuilder address = new StringBuilder();
        append(address, normalizeKunnr(customerCode));
        for (String field : ADDRESS_FIELDS) {
            append(address, row.getString(field));
        }
        return address.length() == 0 ? null : address.toString();
    }

    private static final String[] ADDRESS_FIELDS = {"SHIPTONAME", "ADDRESSLINE1", "ADDRESSLINE2",
            "ADDRESSLINE3", "ADDRESSLINE4", "ADDRESSLINE5", "CITY", "STATEPROVREGION", "POSTALCODE", "COUNTRYCODE"};

    private static void append(StringBuilder address, String value) {
        String part = trimToNull(value);
        if (part != null) {
            if (address.length() > 0) {
                address.append(' ');
            }
            address.append(part);
        }
    }
}
