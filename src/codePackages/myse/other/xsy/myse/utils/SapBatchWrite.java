package other.xsy.myse.utils;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.serializer.SerializerFeature;
import com.rkhd.platform.sdk.http.RkhdHttpClient;
import com.rkhd.platform.sdk.http.RkhdHttpData;
import com.rkhd.platform.sdk.model.BatchOperateResult;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.model.XObject;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** 批量写入由 SAP 映射器构造的同类型记录，保留 SDK 批量序列化会丢弃的显式 null。 */
public final class SapBatchWrite {
    private SapBatchWrite() {
    }

    public static BatchOperateResult update(List<? extends XObject> records,
                                            boolean partialSuccess, boolean admin) throws IOException {
        return write(records, false, partialSuccess, admin);
    }

    public static BatchOperateResult insert(List<? extends XObject> records,
                                            boolean partialSuccess, boolean admin) throws IOException {
        return write(records, true, partialSuccess, admin);
    }

    private static BatchOperateResult write(List<? extends XObject> records, boolean insert,
                                             boolean partialSuccess, boolean admin) throws IOException {
        String apiKey = records.get(0).getApiKey();
        JSONArray batch = new JSONArray(records.size());
        for (XObject record : records) {
            if (!apiKey.equals(record.getApiKey()) || (!insert && record.getId() == null)) {
                throw new IllegalArgumentException("批量写入要求记录类型一致，更新时必须包含 ID");
            }
            JSONObject data = new JSONObject();
            for (String field : record.getAttributeNames()) {
                Object value = record.getAttribute(field);
                if (value instanceof Double || value instanceof Float) {
                    value = new BigDecimal(value.toString());
                }
                data.put(field, value);
            }
            batch.add(new JSONObject().fluentPut("data", data));
        }
        RkhdHttpData request = new RkhdHttpData();
        request.setCall_type(insert ? "POST" : "PATCH");
        request.setCallString("/rest/data/v2.0/xobjects/" + apiKey + "/batch");
        request.putHeader("xsy-execmode", partialSuccess ? "continue" : "stop");
        if (admin) {
            request.putHeader("xsy-criteria", "10");
        }
        request.setBody(JSON.toJSONString(new JSONObject().fluentPut("batchData", batch),
                SerializerFeature.WriteMapNullValue));
        JSONObject response = JSON.parseObject(RkhdHttpClient.instance().performRequest(request));
        if (response == null) {
            throw new IOException("批量写入无返回");
        }
        BatchOperateResult result = new BatchOperateResult();
        Long code = response.getLong("code");
        result.setCode(code);
        result.setSuccess(Long.valueOf(200L).equals(code));
        result.setErrorMessage(response.getString("msg"));
        JSONArray rows = response.getJSONArray("batchData");
        if (rows != null) {
            List<OperateResult> operations = new ArrayList<>(rows.size());
            for (int i = 0; i < rows.size(); i++) {
                JSONObject row = rows.getJSONObject(i);
                OperateResult operation = new OperateResult();
                boolean success = row != null && Long.valueOf(200L).equals(row.getLong("code"));
                operation.setSuccess(success);
                if (success) {
                    JSONObject data = row.getJSONObject("data");
                    if (data != null) {
                        operation.setDataId(data.getLong("id"));
                    }
                } else {
                    String message = row == null ? null : row.getString("msg");
                    operation.setErrorMessage(message == null ? "批量写入无行级错误信息" : message);
                }
                operations.add(operation);
            }
            result.setOperateResults(operations);
        }
        return result;
    }
}
