package other.xsy.myse.apis.delivery;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import other.xsy.myse.apis.delivery.DeliveryNoteData.PreparedDelivery;
import other.xsy.myse.apis.delivery.DeliveryNoteData.RefCache;
import other.xsy.myse.utils.HttpUtil;
import other.xsy.myse.utils.QueryUtil;
import other.xsy.myse.utils.SapEnvelope;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** SAP 发货单入口：拆包 → 预取 → 解析 → 写入 → 组装响应。 */
public class DeliveryNoteService {
    private static final Logger logger = LoggerFactory.getLogger();

    public String execute(String body) {
        try {
            JSONObject root = JSON.parseObject(body);
            if (root == null) {
                // 空报文仍返回原有错误码。
                logger.warn("MYSE-17 请求体为空");
                return HttpUtil.fail("INTERNAL_ERROR", null).toJSONString();
            }

            DeliveryNoteRepository repository = new DeliveryNoteRepository();
            DeliveryNoteMapper mapper = new DeliveryNoteMapper(repository);
            DeliveryNoteWriter writer = new DeliveryNoteWriter(repository);

            List<JSONObject> containers = SapEnvelope.containers(root, "MYSE-17");
            if (containers.isEmpty()) {
                return HttpUtil.fail("PARAM_ERROR", "交货单号(E_DOCNUMBER)不能为空").toJSONString();
            }

            RefCache cache = repository.prefetch(containers);

            // 选项集描述整批只查一次
            Map<String, Map<String, Integer>> picklistMap =
                    QueryUtil.getPicklistDescriptionApiKeyToValue("delivery__c");
            List<PreparedDelivery> prepared = new ArrayList<>();
            for (JSONObject container : containers) {
                PreparedDelivery one = mapper.prepareDelivery(container, cache, picklistMap);
                if (one != null) {
                    prepared.add(one);
                }
            }

            List<String> errors = new ArrayList<>();
            writer.batchUpsertMain(prepared);
            writer.batchSyncDetails(prepared, cache, errors);
            writer.deleteDeliveries(prepared, cache, errors);
            // 批次末尾统一批量重算受影响的订单明细「已发货数量」
            writer.refreshOrderShippedQuantity(cache.affectedOrderDetailIds);

            JSONArray results = new JSONArray(prepared.size());
            for (PreparedDelivery delivery : prepared) {
                results.add(delivery.result);
            }
            return SapEnvelope.response("MYSE-17", "交货单号", results, errors);

        } catch (Exception e) {
            logger.error("MYSE-17 推送交货单处理异常", e);
            return HttpUtil.fail("INTERNAL_ERROR", e.getMessage()).toJSONString();
        }
    }
}
