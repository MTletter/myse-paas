package other.xsy.myse.apis.price;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.ProductPrice__c;
import other.xsy.myse.utils.HttpUtil;
import static other.xsy.myse.utils.JsonValues.normalizeToArray;

import static other.xsy.myse.utils.JsonValues.trimToNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import other.xsy.myse.apis.*;

/** 请求处理阶段编排；保持原接口处理顺序与异常规则。 */
public class PriceConditionService extends PriceConditionSupport {
    final PriceConditionRepository repository = new PriceConditionRepository(this);
    final PriceConditionMapper mapper = new PriceConditionMapper(this);
    final PriceConditionWriter writer = new PriceConditionWriter(this);

    public String execute(String body) {
        try {
            if (body == null || body.isEmpty()) {
                logger.warn(TAG + " 请求体为空，忽略");
                return HttpUtil.success(null).toJSONString();
            }
            JSONObject requestBody = JSON.parseObject(body);

            // CONDITIONS 根节点兼容 单对象（历史报文）/ 数组（批量推送）
            Object conditionsNode = requestBody.get("CONDITIONS");
            JSONArray conditionsArr = normalizeToArray(conditionsNode);
            if (conditionsArr == null || conditionsArr.isEmpty()) {
                logger.warn(TAG + " CONDITIONS 根节点为空，忽略");
                return HttpUtil.success(null).toJSONString();
            }

            // 入参日志：单条打全量，批量只打条数（避免日志膨胀）
            if (conditionsNode instanceof JSONObject) {
                logger.info(TAG + " 入参(单条): " + other.xsy.myse.utils.ApiLog.summary(requestBody));
                logger.debug(TAG + " 入参(单条): " + requestBody.toJSONString());
            } else {
                logger.info(TAG + " 入参(批量): 条数=" + conditionsArr.size());
            }

            // ====== 预收集业务键 ======
            // idocs 仅用于日志/写入 idoc__c 字段（不再是唯一键），预查询靠 materialNos
            Set<String> materialNos = new HashSet<>();
            for (int i = 0; i < conditionsArr.size(); i++) {
                JSONObject c = conditionsArr.getJSONObject(i);
                if (c == null) {
                    continue;
                }
                String mn = trimToNull(c.getString("MATERIAL_NO"));
                if (mn != null) {
                    materialNos.add(mn);
                }
            }

            // ====== 一次 IN 批量预查询（循环内零反查 SQL）======
            // 唯一键 = 订货号(catelogNumber__c) + 价格表名(condTable__c)，不再用 idoc__c
            Map<String, Long> productIdMap = repository.queryProductIds(materialNos);
            Set<Long> productIds = new LinkedHashSet<>(productIdMap.values());
            Map<String, ExistingPrice> existingPriceMap = repository.queryExistingPrices(productIds);

            // ====== 逐条构建（不写库），失败只记 log ======
            List<ProductPrice__c> toInsert = new ArrayList<>();
            List<ProductPrice__c> toUpdate = new ArrayList<>();
            Set<String> pendingNewKeys = new HashSet<>();
            int failCount = 0;
            for (int i = 0; i < conditionsArr.size(); i++) {
                JSONObject conditions = conditionsArr.getJSONObject(i);
                String idocNumber = conditions == null ? null : conditions.getString("IDOC_NUMBER");
                try {
                    if (conditions == null) {
                        throw new RuntimeException("CONDITIONS 数组元素为空");
                    }
                    // 同批重复(订货号+价格表名)：已构建过新增的不再重复插入（防重复键）
                    String dupKey = mapper.buildPriceKey(conditions, productIdMap);
                    if (dupKey != null && !pendingNewKeys.add(dupKey)) {
                        logger.warn(TAG + " 同批重复(订货号+价格表名)，跳过: key=" + dupKey
                                + " idoc=" + idocNumber);
                        continue;
                    }
                    ProductPrice__c pp = mapper.buildPrice(conditions, existingPriceMap, productIdMap);
                    if (pp.getId() != null) {
                        toUpdate.add(pp);
                    } else {
                        toInsert.add(pp);
                    }
                } catch (Exception e) {
                    failCount++;
                    logger.error(TAG + " 价格处理失败 idoc=" + idocNumber + " err=" + e.getMessage(), e);
                }
            }

            // ====== 批量写入（先 insert 后 update，分批 200）======
            int insertFail = writer.batchWrite(toInsert, true);
            int updateFail = writer.batchWrite(toUpdate, false);
            failCount += insertFail + updateFail;

            logger.info(TAG + " 推送完成: total=" + conditionsArr.size()
                    + " success=" + (conditionsArr.size() - failCount) + " fail=" + failCount);
            return HttpUtil.success(null).toJSONString();

        } catch (Exception e) {
            logger.error(TAG + " 价格主数据处理异常", e);
            return HttpUtil.success(null).toJSONString();
        }
    }
}
