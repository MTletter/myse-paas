package other.xsy.myse.apis.material;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.model.BatchOperateResult;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.model.XObject;
import com.rkhd.platform.sdk.service.XObjectService;
import com.rkhd.platform.sdk.http.RkhdHttpClient;
import com.rkhd.platform.sdk.http.RkhdHttpData;
import com.rkhd.platform.sdk.data.model.Product;
import com.rkhd.platform.sdk.data.model.ProductOrg__c;
import com.rkhd.platform.sdk.data.model.ProductPack__c;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import other.xsy.myse.apis.*;

/** 批量写入和回写；保持原接口处理顺序与异常规则。 */
final class MaterialWriter extends MaterialSupport {
    private final MaterialService context;

    MaterialWriter(MaterialService context) {
        this.context = context;
    }

    Long upsertProduct(JSONObject material, String materialNo, String materialDesc,
                               Double weight, String weightUnit, Double volume, String volumeUnit,
                               Boolean masterPact, String materialGrp,
                               String division, Map<String, Long> productIdMap) throws Exception {
        Long existingId = productIdMap.get(materialNo);
        boolean isUpdate = existingId != null;
        Product product = new Product();
        if (isUpdate) {
            product.setId(existingId);
        } else {
            product.setEntityType(PRODUCT_BUSI_TYPE);
            product.setParentId(PRODUCT_PARENT_ID);
        }
        product.setUnit("无");
        product.setProductName(materialNo);
        product.setProDescription__c(materialDesc);
        product.setProductCode__c(materialNo);
        product.setKzkfg__c(masterPact);
        product.setMatkl__c(materialGrp);
        if (weight != null) {
            product.setWeight__c(weight);
        }
        if (weightUnit != null) {
            product.setWeightUnit__c(weightUnit);
        }
        if (volume != null) {
            product.setVolume__c(volume);
        }
        if (volumeUnit != null) {
            product.setVolumeUnit__c(volumeUnit);
        }
        product.setBwkey__c(material.getString("PLANT"));
        product.setSpart__c(division);
        OperateResult result;
        try {
            if (isUpdate) {
                result = XObjectService.instance().update(product);
            } else {
                result = XObjectService.instance().insert(product, true);
            }
        } catch (Exception e) {
            throw new RuntimeException("保存产品失败 materialNo=" + materialNo + ": " + e.getMessage(), e);
        }
        if (!Boolean.TRUE.equals(result.getSuccess())) {
            throw new RuntimeException("保存产品失败 materialNo=" + materialNo + ": " + result.getErrorMessage());
        }
        Long productId = isUpdate ? existingId : result.getDataId();
        if (productId == null) {
            throw new RuntimeException("产品保存后未获取到 id materialNo=" + materialNo);
        }
        if (!isUpdate) {
            // 新增成功回填 Map，防止同批重复物料号二次 insert
            productIdMap.put(materialNo, productId);
        }
        logger.info(TAG + (isUpdate ? " 产品已存在，更新: " : " 新增产品: ") + "materialNo=" + materialNo);
        return productId;
    }

    void syncProductOrgs(Long productId, JSONArray salesArea, String materialNo,
                                 Map<String, Long> salesOrgMap) throws Exception {
        // 已有记录：唯一键 → 记录 id
        Map<String, Long> existing = context.repository.queryExistingProductOrgs(productId);

        // 本次报文构建：唯一键 → 记录（同一唯一键后出现的覆盖先出现的）
        Map<String, ProductOrg__c> byKey = new LinkedHashMap<String, ProductOrg__c>();
        for (int i = 0; i < salesArea.size(); i++) {
            JSONObject item = salesArea.getJSONObject(i);
            if (item == null) {
                continue;
            }
            String salesOrgCode = item.getString("SALES_ORG");
            Long salesOrgId = null;
            if (salesOrgCode != null && !salesOrgCode.trim().isEmpty()) {
                salesOrgId = salesOrgMap.get(salesOrgCode.trim());
                if (salesOrgId == null) {
                    logger.warn(TAG + " 未找到销售组织 saleorg__c: name=" + salesOrgCode);
                }
            }
            Integer channel = parseInteger(item.getString("CHANNEL"));

            String key = productOrgKey(productId, salesOrgId, channel);
            if (byKey.containsKey(key)) {
                logger.warn(TAG + " 同批重复(产品+销售组织+渠道)，后一条覆盖前一条: key=" + key);
            }

            ProductOrg__c org = new ProductOrg__c();
            org.setProduct__c(productId);

            if (salesOrgCode != null && !salesOrgCode.trim().isEmpty()) {
                org.setName(materialNo + "-" + salesOrgCode);
                if (salesOrgId != null) {
                    org.setSalesOrg__c(salesOrgId);
                }
            } else {
                org.setName(materialNo + "-org" + i);
            }

            if (channel != null) {
                org.setDisChannel__c(channel);
            }
            String v;
            if ((v = item.getString("PRICE_GRP")) != null) org.setMaterialPriceGroup__c(v);
            if ((v = item.getString("DISTRI_STATUS")) != null) org.setDistriStatus__c(v);
            if ((v = item.getString("SALES_UNIT")) != null) org.setSalesUnit__c(v);
            if ((v = item.getString("CAT_GROUP")) != null) org.setProductCategoryGroup__c(v);
            if ((v = item.getString("DispatchCenter")) != null) org.setShippingCenter__c(v);
            if ((v = item.getString("SoldOnInternet")) != null) org.setInternetSales__c(v);
            if ((v = item.getString("RestrictionPrice")) != null) org.setPriceRestriction__c(v);
            if ((v = item.getString("MATERIAL_GROUP2")) != null) org.setMvgr2__c(v);
            if ((v = item.getString("MOQ")) != null) {
                Double moq=Double.parseDouble(v);
                org.setMoq__c(moq.longValue());
            }
            //  DELIVERY_UNIT
            if ((v = item.getString("DELIVERY_UNIT")) != null) {
                Double deUnit=Double.parseDouble(v);
                org.setDeliveryUnit__c(deUnit.longValue());
            }

            byKey.put(key, org);
        }

        // 分流：命中已有 → 更新；未命中 → 新增
        List<ProductOrg__c> toUpdate = new ArrayList<ProductOrg__c>();
        List<ProductOrg__c> toInsert = new ArrayList<ProductOrg__c>();
        for (Map.Entry<String, ProductOrg__c> e : byKey.entrySet()) {
            ProductOrg__c org = e.getValue();
            Long existId = existing.get(e.getKey());
            if (existId != null) {
                org.setId(existId);
                toUpdate.add(org);
            } else {
                org.setEntityType(PRODUCT_ORG_BUSI_TYPE);
                toInsert.add(org);
            }
        }
        // 先更新后新增：同一产品下唯一键唯一，先更新可避免与历史残留记录撞唯一键
        batchUpdateChildren(toUpdate, "productOrg__c");
        batchInsertChildren(toInsert, "productOrg__c");
        logger.info(TAG + " 产品组织同步完成 productId=" + productId
                + " 本次=" + byKey.size() + " 更新=" + toUpdate.size() + " 新增=" + toInsert.size()
                + " 已有记录=" + existing.size());
    }

    void syncProductPacks(Long productId, JSONArray units) throws Exception {
        deleteChildren("productPack__c", productId, false);

        List<ProductPack__c> toInsert = new ArrayList<>();
        for (int i = 0; i < units.size(); i++) {
            JSONObject item = units.getJSONObject(i);
            if (item == null) {
                continue;
            }
            ProductPack__c pack = new ProductPack__c();
            pack.setProduct__c(productId);
            pack.setEntityType(PRODUCT_PACK_BUSI_TYPE);

            // 用户确认：PkgType → name，PkgUnits → packageUnit__c
            String v2;
            if ((v2 = item.getString("PkgType")) != null) pack.setName(v2);
            if ((v2 = item.getString("PkgUnits")) != null) pack.setPackageUnit__c(v2);
            if ((v2 = item.getString("PkgDesc")) != null) pack.setPackageDescription__c(v2);

            Long pkgQty = parseLong(item.getString("PkgQty"));
            if (pkgQty != null) {
                pack.setPackageQuantity__c(pkgQty);
            }
            Double pkgWeight = parseDouble(item.getString("PkgWeight"));
            if (pkgWeight != null) {
                pack.setPackageWeight__c(pkgWeight);
            }
            if ((v2 = item.getString("PkgWeightUnit")) != null) pack.setWeightUnit__c(v2);
            Double pkgDim = parseDouble(item.getString("PkgDimension"));
            if (pkgDim != null) {
                pack.setPackageDimension__c(pkgDim);
            }
            if ((v2 = item.getString("PkgDimensionUnit")) != null) pack.setDimensionUnit__c(v2);
            // StdPackageQty
            Long stdPackageQty = parseLong(item.getString("StdPackageQty"));
            if (stdPackageQty != null) {
                pack.setStandardPackageQuantity__c(stdPackageQty);
            }
            toInsert.add(pack);
        }
        batchInsertChildren(toInsert, "productPack__c");
    }

    <T extends XObject> void batchInsertChildren(List<T> list, String entityApiName) throws Exception {
        batchWriteChildren(list, entityApiName, true);
    }

    <T extends XObject> void batchUpdateChildren(List<T> list, String entityApiName) throws Exception {
        batchWriteChildren(list, entityApiName, false);
    }

    <T extends XObject> void batchWriteChildren(List<T> list, String entityApiName, boolean insert) throws Exception {
        String action = insert ? "写入" : "更新";
        if (list.isEmpty()) {
            return;
        }
        int success = 0;
        for (int from = 0; from < list.size(); from += CHILD_BATCH_SIZE) {
            List<T> part = list.subList(from, Math.min(from + CHILD_BATCH_SIZE, list.size()));
            BatchOperateResult br;
            try {
                br = insert ? XObjectService.instance().insert(part, true)
                        : XObjectService.instance().update(part);
            } catch (Exception e) {
                throw new RuntimeException("批量" + action + "子表失败 entity=" + entityApiName + ": " + e.getMessage(), e);
            }
            if (br == null || !Boolean.TRUE.equals(br.getSuccess())) {
                throw new RuntimeException("批量" + action + "子表失败 entity=" + entityApiName + ": "
                        + (br == null ? "null" : br.getErrorMessage()));
            }
            if (br.getOperateResults() != null) {
                for (OperateResult r : br.getOperateResults()) {
                    if (r != null && Boolean.TRUE.equals(r.getSuccess())) {
                        success++;
                    } else if (r != null) {
                        logger.error(TAG + " 子表单条" + action + "失败 entity=" + entityApiName + " err=" + r.getErrorMessage());
                    }
                }
            }
        }
        logger.info(TAG + " 批量" + action + "子表 entity=" + entityApiName + " 成功=" + success + "/" + list.size());
    }

    void deleteChildren(String entityApiName, Long productId, boolean isOrg) throws Exception {
        List<Long> ids = new ArrayList<>();
        String xoql = "SELECT id FROM " + entityApiName + " WHERE product__c = " + productId;
        logger.debug(TAG + " 内部XOQL(删前查旧): " + xoql);
        try {
            RkhdHttpData httpData = RkhdHttpData.newBuilder()
                    .callString("/rest/data/v2.0/query/xoql")
                    .callType("POST")
                    .formData("xoql", xoql)
                    .build();
            String respStr = RkhdHttpClient.instance().performRequest(httpData);
            if (respStr != null && !respStr.trim().isEmpty()) {
                JSONObject resp = JSON.parseObject(respStr);
                JSONArray records = extractRecords(resp);
                if (records != null) {
                    for (int i = 0; i < records.size(); i++) {
                        JSONObject j = records.getJSONObject(i);
                        Object id = j.get("id");
                        if (id != null) {
                            ids.add(Long.parseLong(id.toString()));
                        }
                    }
                } else {
                    logger.warn(TAG + " 内部XOQL响应缺少 records 字段 entity=" + entityApiName + " productId=" + productId);
                }
            }
        } catch (Exception e) {
            logger.warn(TAG + " 内部XOQL查询旧子表失败 entity=" + entityApiName + " productId=" + productId + " : " + e.getMessage());
        }
        if (ids.isEmpty()) {
            return;
        }
        List<XObject> toDelete = new ArrayList<>();
        for (Long id : ids) {
            XObject stub = isOrg ? new ProductOrg__c() : new ProductPack__c();
            stub.setId(id);
            toDelete.add(stub);
        }
        try {
            XObjectService.instance().delete(toDelete,true);
            logger.info(TAG + " 删除旧子表成功 entity=" + entityApiName + " productId=" + productId + " 数量=" + ids.size());
        } catch (Exception e) {
            throw new RuntimeException("删除旧子表失败 entity=" + entityApiName + ": " + e.getMessage(), e);
        }
    }
}
