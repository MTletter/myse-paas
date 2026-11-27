package other.xsy.myse.apis.price;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.ProductPrice__c;

import static other.xsy.myse.utils.JsonValues.trimToNull;

import java.util.List;
import java.util.Map;

import other.xsy.myse.apis.*;

/** 报文解析与实体构造；保持原接口处理顺序与异常规则。 */
final class PriceConditionMapper extends PriceConditionSupport {
    private final PriceConditionService context;

    PriceConditionMapper(PriceConditionService context) {
        this.context = context;
    }

    ProductPrice__c buildPrice(JSONObject conditions, Map<String, ExistingPrice> existingPriceMap,
                                       Map<String, Long> productIdMap) {
        String idocNumber = trimToNull(conditions.getString("IDOC_NUMBER"));
        if (idocNumber == null) {
            throw new RuntimeException("IDOC_NUMBER 不能为空");
        }

        Long sysChgDate = conditions.getLong("SYS_CHG_DATE");
        Long sysChgTime = conditions.getLong("SYS_CHG_TIME");
        Integer condTable = conditions.getInteger("COND_TABLE");
        String condType = conditions.getString("COND_TYPE");
        String materialNo = trimToNull(conditions.getString("MATERIAL_NO"));
        String companyCode = conditions.getString("COMPANY_CODE");

        // ====== CONDITION_INFO 嵌套对象 ======
        JSONObject conditionInfo = conditions.getJSONObject("CONDITION_INFO");
        if (conditionInfo == null) {
            throw new RuntimeException("CONDITION_INFO 不能为空 idoc=" + idocNumber);
        }
        Long validFr = conditionInfo.getLong("VALID_FR");
        Long validTo = conditionInfo.getLong("VALID_TO");
        JSONObject condition = conditionInfo.getJSONObject("CONDITION");
        if (condition == null) {
            throw new RuntimeException("CONDITION 不能为空 idoc=" + idocNumber);
        }
        Double rate = condition.getDouble("RATE");
        String rateUnit = condition.getString("RATE_UNIT");
        Integer condPrcUnitInt = condition.getInteger("COND_PRC_UNIT");
        String condUnit = condition.getString("COND_UNIT");
        // COND_PRC_UNIT：JSON 中是整数(1)，模型类是 String
        String condPrcUnit = condPrcUnitInt != null ? String.valueOf(condPrcUnitInt) : null;

        // ====== 物料号 → 产品 id（预查询 map，不再逐条查）======
        Long productId = materialNo == null ? null : productIdMap.get(materialNo);
        if (materialNo != null && productId == null) {
            logger.warn(TAG + " 未找到物料号对应的产品: materialNo=" + materialNo + "，catelogNumber__c 将留空");
        }

        // ====== 价格表名：SAP COND_TABLE label（505/521）→ 选项 code（1/2）======
        Integer condTableCode = null;
        if (condTable != null) {
            condTableCode = COND_TABLE_OPTION_MAP.get(String.valueOf(condTable));
            if (condTableCode == null) {
                logger.warn(TAG + " 未知的 COND_TABLE 值，未映射到选项（将留空）: " + condTable);
            }
        }

        // ====== 唯一键 = 订货号(catelogNumber__c) + 价格表名(condTable__c) ======
        // 组不成唯一键 → 报错跳过（老板 2026-10-22 定：不退回 idoc 判断，也不当新增写入）
        if (productId == null) {
            throw new RuntimeException("订货号为空（物料号未匹配到产品，无法组成唯一键）materialNo=" + materialNo
                    + " idoc=" + idocNumber);
        }
        if (condTableCode == null) {
            throw new RuntimeException("价格表名为空（COND_TABLE=" + condTable
                    + " 未映射到选项，无法组成唯一键）idoc=" + idocNumber);
        }
        String key = priceKey(productId, condTableCode);
        ExistingPrice existing = existingPriceMap.get(key);
        Long existingId = existing == null ? null : existing.id;

        ProductPrice__c pp = new ProductPrice__c();
        if (existingId != null) {
            pp.setId(existingId);
        } else {
            pp.setEntityType(PRICE_BUSI_TYPE);
        }

        // ====== 赋值 ======
        pp.setIdoc__c(idocNumber);
        pp.setSysChgDate__c(sysChgDate);
        pp.setSysChgTime__c(sysChgTime);
        pp.setCondTable__c(condTableCode);
        pp.setCondType__c(condType);
        // companyCode__c / account__c 当前留空（SAP 入参未传）
        pp.setCompanyCode__c(companyCode);
        pp.setCatelogNumber__c(productId);
        pp.setValidFr__c(validFr);
        pp.setValidTo__c(validTo);
        pp.setPrice__c(rate);
        pp.setRateUnit__c(rateUnit);
        pp.setCondPrcUnit__c(condPrcUnit);
        pp.setCondUnit__c(condUnit);
        return pp;
    }

    String buildPriceKey(JSONObject conditions, Map<String, Long> productIdMap) {
        if (conditions == null) {
            return null;
        }
        String materialNo = trimToNull(conditions.getString("MATERIAL_NO"));
        Long productId = materialNo == null ? null : productIdMap.get(materialNo);
        Integer condTable = conditions.getInteger("COND_TABLE");
        Integer condTableCode = condTable == null ? null
                : COND_TABLE_OPTION_MAP.get(String.valueOf(condTable));
        if (productId == null || condTableCode == null) {
            return null;
        }
        return priceKey(productId, condTableCode);
    }

    String buildInClauseIds(List<Long> values) {
        StringBuilder sb = new StringBuilder();
        for (Long v : values) {
            if (sb.length() > 0) {
                sb.append(",");
            }
            sb.append(v);
        }
        return sb.toString();
    }
}
