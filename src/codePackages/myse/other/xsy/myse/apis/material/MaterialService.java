package other.xsy.myse.apis.material;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import other.xsy.myse.utils.HttpUtil;
import static other.xsy.myse.utils.JsonValues.normalizeToArray;
import other.xsy.myse.utils.StringUtil;

import java.util.Map;

import other.xsy.myse.apis.*;

/** 请求处理阶段编排；保持原接口处理顺序与异常规则。 */
public class MaterialService extends MaterialSupport {
    final MaterialRepository repository = new MaterialRepository(this);
    final MaterialWriter writer = new MaterialWriter(this);

    public String execute(String body) {
        try {
            if (body == null || body.isEmpty()) {
                logger.warn(TAG + " 请求体为空，忽略");
                return HttpUtil.success(null).toJSONString();
            }
            JSONObject requestBody = JSON.parseObject(body);

            // MATERIAL 根节点兼容 单对象（历史报文）/ 数组（批量推送），统一归一化后循环处理
            Object materialNode = requestBody.get("MATERIAL");
            JSONArray materials = normalizeToArray(materialNode);
            if (materials == null || materials.isEmpty()) {
                logger.warn(TAG + " MATERIAL 根节点为空，忽略");
                return HttpUtil.success(null).toJSONString();
            }

            // 入参日志：单条打全量，批量只打条数（避免日志膨胀）
            if (materialNode instanceof JSONObject) {
                logger.info(TAG + " 入参(单条): " + other.xsy.myse.utils.ApiLog.summary(requestBody));
                logger.debug(TAG + " 入参(单条): " + requestBody.toJSONString());
            } else {
                logger.info(TAG + " 入参(批量): 条数=" + materials.size());
            }

            // ====== 预查询：收集全量物料涉及的销售组织编码 / 物料号，一次 IN 批量查出（禁止循环内逐条查询）======
            Map<String, Long> salesOrgMap = repository.querySaleOrgIdsByNames(collectSalesOrgNames(materials));
            Map<String, Long> productIdMap = repository.queryProductIdsByCodes(collectMaterialNos(materials));

            // ====== 逐条处理：单条失败不影响其它，成功/失败只记 log ======
            int successCount = 0;
            for (int i = 0; i < materials.size(); i++) {
                JSONObject material = materials.getJSONObject(i);
                String materialNo = material == null ? null : material.getString("MATERIAL_NO");
                try {
                    if (material == null) {
                        throw new RuntimeException("MATERIAL 数组元素为空");
                    }
                    processOne(material, salesOrgMap, productIdMap);
                    successCount++;
                } catch (Exception e) {
                    logger.error(TAG + " 物料处理失败 materialNo=" + materialNo + " err=" + e.getMessage(), e);
                }
            }
            logger.info(TAG + " 推送完成: total=" + materials.size()
                    + " success=" + successCount + " fail=" + (materials.size() - successCount));
            return HttpUtil.success(null).toJSONString();

        } catch (Exception e) {
            logger.error(TAG + " 物料主数据处理异常", e);
            return HttpUtil.success(null).toJSONString();
        }
    }

    void processOne(JSONObject material,
                            Map<String, Long> salesOrgMap, Map<String, Long> productIdMap) throws Exception {
        // ====== 必填：物料号 ======
        String materialNo = material.getString("MATERIAL_NO");
        if (materialNo == null || materialNo.trim().isEmpty()) {
            throw new RuntimeException("MATERIAL_NO 不能为空");
        }
        materialNo = materialNo.trim();

        // ====== 控制字段（仅日志，不落库）======
        logger.info(TAG + " 处理物料: materialNo=" + materialNo
                + ", IDOC_NUMBER=" + material.getString("IDOC_NUMBER")
                + ", MSGTYPE=" + material.getString("MSGTYPE"));

        // ====== 产品基础字段 ======
        String materialDesc = material.getString("MATERIAL_DESC");
        Double weight = parseDouble(material.getString("Weight"));
        String weightUnit = material.getString("WeightUnit");
        Double volume = parseDouble(material.getString("Volume"));
        String volumeUnit = material.getString("VolumeUnit");

        Boolean masterPact = false;
        if(StringUtil.isNotBlank(material.getString("MasterPact"))){
            masterPact=true;
        }

        String materialGrp = material.getString("MATERIAL_GRP");
        String division = material.getString("DIVISION");

        // ====== upsert 产品 ======
        Long productId = writer.upsertProduct(material, materialNo, materialDesc,
                weight, weightUnit, volume, volumeUnit,
                masterPact, materialGrp, division, productIdMap);

        // ====== 子表：产品组织 SALES_AREA_INFO ======
        // SAP 单条时传对象、多条时传数组，统一归一化为数组
        JSONArray salesArea = normalizeToArray(material.get("SALES_AREA_INFO"));
        if (salesArea != null && !salesArea.isEmpty()) {
            writer.syncProductOrgs(productId, salesArea, materialNo, salesOrgMap);
        }

        // ====== 子表：产品包装 MATERIAL_UNITS ======
        JSONArray units = normalizeToArray(material.get("MATERIAL_UNITS"));
        if (units != null && !units.isEmpty()) {
            writer.syncProductPacks(productId, units);
        }

        logger.info(TAG + " 物料处理成功: materialNo=" + materialNo);
    }
}
