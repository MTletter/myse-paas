package other.xsy.myse.apis;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.api.annotations.RequestMethod;
import com.rkhd.platform.sdk.api.annotations.RestApi;
import com.rkhd.platform.sdk.api.annotations.RestBeanParam;
import com.rkhd.platform.sdk.api.annotations.RestMapping;
import other.xsy.myse.apis.delivery.DeliveryNoteMapper;
import other.xsy.myse.apis.delivery.DeliveryNoteRepository;
import other.xsy.myse.apis.delivery.DeliveryNoteWriter;
import other.xsy.myse.utils.HttpUtil;
import static other.xsy.myse.utils.JsonValues.getItems;
import other.xsy.myse.utils.QueryUtil;

import other.xsy.myse.apis.delivery.DeliveryNoteData.RefCache;
import other.xsy.myse.apis.delivery.DeliveryNoteData.PreparedDelivery;

/** SAP 发货单入口：拆包 → 预取 → 解析 → 写入 → 组装响应。 */
@RestApi(baseUrl = "/myse")
public class Myse17DeliveryNoteApi {
    private static final Logger logger = LoggerFactory.getLogger();

    @RestMapping(value = "/document/delivery-note", method = RequestMethod.POST)
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-17", body, () -> handleExecute(body));
    }

    private String handleExecute(String body) {
        try {
            DeliveryNoteRepository repository = new DeliveryNoteRepository();
            DeliveryNoteMapper mapper = new DeliveryNoteMapper(repository);
            DeliveryNoteWriter writer = new DeliveryNoteWriter(repository);
            // ===== 阶段 0：拆单据容器（兼容两种报文格式）=====
            JSONObject root = JSON.parseObject(body);
            List<JSONObject> containers = splitContainers(root);
            if (containers.isEmpty()) {
                return HttpUtil.fail("PARAM_ERROR", "交货单号(E_DOCNUMBER)不能为空").toJSONString();
            }

            // ===== 阶段 A：批量预取（整批只查一次库）=====
            RefCache cache = repository.prefetch(containers);

            // ===== 阶段 B：解析（只构造对象，不落库）=====
            // 选项集描述整批只查一次（原来每单调一次）
            Map<String, Map<String, Integer>> picklistMap =
                    QueryUtil.getPicklistDescriptionApiKeyToValue("delivery__c");
            List<PreparedDelivery> prepared = new ArrayList<>();
            for (JSONObject container : containers) {
                PreparedDelivery one = mapper.prepareDelivery(container, cache, picklistMap);
                if (one != null) {
                    prepared.add(one);
                }
            }

            // ===== 阶段 C：批量落库 =====
            List<String> errors = new ArrayList<>();
            writer.batchUpsertMain(prepared);
            writer.batchSyncDetails(prepared, cache, errors);
            writer.deleteDeliveries(prepared, cache, errors);
            // 批次末尾统一批量重算受影响的订单明细「已发货数量」
            writer.refreshOrderShippedQuantity(cache.affectedOrderDetailIds);

            return buildResponse(prepared, errors);

        } catch (Exception e) {
            logger.error("MYSE-17 推送交货单处理异常", e);
            return HttpUtil.fail("INTERNAL_ERROR", e.getMessage()).toJSONString();
        }
    }

    private List<JSONObject> splitContainers(JSONObject root) {
        List<JSONObject> containers = new ArrayList<>();
        JSONArray outputItems = getItems(root, "T_OUTPUT");
        if (outputItems != null && !outputItems.isEmpty()) {
            for (int i = 0; i < outputItems.size(); i++) {
                JSONObject one = outputItems.getJSONObject(i);
                if (one == null) {
                    logger.warn("MYSE-17 T_OUTPUT 第 " + i + " 条为空，跳过");
                    continue;
                }
                containers.add(one);
            }
            logger.info("MYSE-17 报文格式: T_OUTPUT 批量包装, 单据数=" + containers.size());
        } else {
            containers.add(root);
        }
        return containers;
    }

    /** 保留首条字段兼容、逐单结果、批次错误及原成功/错误日志。 */
    private String buildResponse(List<PreparedDelivery> prepared, List<String> errors) {
        JSONArray results = new JSONArray();
        JSONObject firstResult = null;
        for (PreparedDelivery p : prepared) {
            results.add(p.result);
            if (firstResult == null) {
                firstResult = p.result;
            }
        }
        if (results.isEmpty()) {
            return HttpUtil.fail("PARAM_ERROR", "交货单号(E_DOCNUMBER)不能为空").toJSONString();
        }

        JSONObject data = new JSONObject();
        if (firstResult != null) {
            // 顶层保留第一条的结果字段（向后兼容：老前端单条场景直接读顶层）
            for (String key : firstResult.keySet()) {
                data.put(key, firstResult.get(key));
            }
        }
        data.put("total", results.size());
        data.put("results", results);
        // 批量落库的失败原因随出参返回（之前只能翻平台日志才知道明细没进去）
        if (!errors.isEmpty()) {
            data.put("errors", errors);
            logger.error("MYSE-17 批量落库存在失败 " + errors.size() + " 条: " + errors);
        }
        logger.info("MYSE-17 批量处理完成: 单据数=" + results.size() + ", 失败=" + errors.size());
        return HttpUtil.success(data).toJSONString();
    }
}
