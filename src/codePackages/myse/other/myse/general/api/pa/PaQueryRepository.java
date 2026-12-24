package other.myse.general.api.pa;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.service.XoqlService;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

import static other.myse.general.api.pa.PaQueryJson.text;

/** P&A 补充信息的 XOQL 查询。单批失败时保留已取得的结果，继续查询后续批次。 */
final class PaQueryRepository {

    static final String BOX_PACK_TYPE = "BOX";
    private static final Logger logger = LoggerFactory.getLogger();
    private static final int BATCH_SIZE = 500;

    Map<String, JSONObject> findProducts(Set<String> catalogNumbers) {
        Map<String, JSONObject> products = new HashMap<>();
        queryBatches("product", catalogNumbers,
                batch -> "SELECT id, productName, productCode__c, description, kzkfg__c, enableStatus, unit, weight__c, weightUnit__c, "
                        + "matkl__c FROM product WHERE productName IN (" + quotedIn(batch) + ")",
                row -> {
                    String name = text(row, "productName");
                    if (!name.isEmpty()) {
                        products.put(name, row);
                    }
                });
        return products;
    }

    Map<String, JSONObject> findPacks(Set<String> productIds, Set<String> salesUnits) {
        Map<String, JSONObject> packs = new HashMap<>();
        Set<String> packTypes = new LinkedHashSet<>(salesUnits);
        packTypes.add(BOX_PACK_TYPE);
        String unitIn = quotedIn(packTypes);
        queryBatches("productPack", productIds,
                batch -> "SELECT id, name, product__c, packageQuantity__c, standardPackageQuantity__c, "
                        + "packageUnit__c FROM productPack__c WHERE product__c IN ("
                        + String.join(",", batch) + ") AND name IN (" + unitIn + ")",
                row -> {
                    String productId = text(row, "product__c");
                    String unit = text(row, "name");
                    if (!productId.isEmpty() && !unit.isEmpty()) {
                        packs.put(productId + "|" + unit, row);
                    }
                });
        return packs;
    }

    Map<String, JSONArray> findProductOrgs(Set<String> productIds, String salesOrg) {
        Map<String, JSONArray> orgsByProduct = new HashMap<>();
        queryBatches("productOrg", productIds,
                batch -> "SELECT id, product__c, salesUnit__c, moq__c, materialPriceGroup__c, productCategoryGroup__c, deliveryUnit__c"
                        + " FROM productOrg__c WHERE salesOrg__c.name=" + quote(String.valueOf(salesOrg))
                        + " and product__c IN (" + String.join(",", batch) + ")",
                row -> {
                    String productId = text(row, "product__c");
                    if (!productId.isEmpty()) {
                        orgsByProduct.computeIfAbsent(productId, ignored -> new JSONArray()).add(row);
                    }
                });
        return orgsByProduct;
    }

    Map<String, String> findFamilies(Set<String> mpgs, Set<String> productLines) {
        Map<String, String> families = new HashMap<>();
        if (mpgs.isEmpty() || productLines.isEmpty()) {
            return families;
        }
        String sql = "SELECT id, name, mpg__c, productLine__c FROM family1__c WHERE mpg__c IN ("
                + quotedIn(mpgs) + ") AND productLine__c IN (" + quotedIn(productLines) + ") LIMIT 0, 1000";
        long startAt = System.currentTimeMillis();
        try {
            queryRows(sql, row -> {
                String mpg = text(row, "mpg__c");
                String line = text(row, "productLine__c");
                String name = text(row, "name");
                if (!mpg.isEmpty() && !line.isEmpty() && !name.isEmpty()) {
                    families.putIfAbsent(mpg + "|" + line, name);
                }
            });
        } catch (Exception e) {
            logger.error("PaQuery family 查询失败, mpgCount=" + mpgs.size() + ", lineCount=" + productLines.size(), e);
        }
        logger.info("PaQuery family 查询完成, matchedCount=" + families.size()
                + ", costMs=" + (System.currentTimeMillis() - startAt));
        return families;
    }

    Map<String, String> findPaymentDescriptions(Set<String> names) {
        Map<String, String> descriptions = new HashMap<>();
        queryBatches("payment", names,
                batch -> "SELECT name, description__c FROM payment__c WHERE name IN (" + quotedIn(batch) + ") ORDER BY id",
                row -> {
                    String name = text(row, "name");
                    String description = text(row, "description__c");
                    if (!name.isEmpty() && !description.isEmpty()) {
                        descriptions.putIfAbsent(name, description);
                    }
                });
        return descriptions;
    }

    /** 单位转换对象的 ISO(name) → MU(mu__c)，用于返回字段显示。 */
    Map<String, String> findUnitNames(Set<String> codes) {
        Map<String, String> units = new HashMap<>();
        queryBatches("unitConv", codes,
                batch -> "SELECT name, mu__c FROM unitConv__c WHERE name IN (" + quotedIn(batch) + ") ORDER BY id",
                row -> {
                    String iso = text(row, "name");
                    String mu = text(row, "mu__c");
                    if (!iso.isEmpty() && !mu.isEmpty()) {
                        units.putIfAbsent(iso, mu);
                    }
                });
        return units;
    }

    Map<String, String> findShippingPoints(Set<String> codes) {
        Map<String, String> descriptions = new HashMap<>();
        queryBatches("shippingPoint", codes,
                batch -> "SELECT id, name, shipToDesc__c FROM shippingPoint__c WHERE name IN ("
                        + quotedIn(batch) + ") LIMIT 0, 5000",
                row -> {
                    String name = text(row, "name");
                    String description = text(row, "shipToDesc__c");
                    if (!name.isEmpty() && !description.isEmpty()) {
                        descriptions.putIfAbsent(name, description);
                    }
                });
        return descriptions;
    }

    private void queryBatches(String object, Set<String> keys, Function<List<String>, String> buildSql,
                              Consumer<JSONObject> readRow) {
        if (keys.isEmpty()) {
            return;
        }
        long startAt = System.currentTimeMillis();
        List<String> values = new ArrayList<>(keys);
        int batchCount = 0;
        int failedBatches = 0;
        for (int from = 0; from < values.size(); from += BATCH_SIZE) {
            List<String> batch = values.subList(from, Math.min(from + BATCH_SIZE, values.size()));
            String sql = buildSql.apply(batch);
            batchCount++;
            try {
                queryRows(sql, readRow);
            } catch (Exception e) {
                failedBatches++;
                logger.error("PaQuery " + object + " 查询失败, batch=" + batchCount + ", inputCount=" + batch.size(), e);
            }
        }
        logger.info("PaQuery " + object + " 查询完成, inputCount=" + values.size()
                + ", batchCount=" + batchCount + ", failedBatches=" + failedBatches
                + ", costMs=" + (System.currentTimeMillis() - startAt));
    }

    private void queryRows(String sql, Consumer<JSONObject> readRow) throws Exception {
        QueryResult<JSONObject> result = XoqlService.instance().query(sql);
        if (result != null && result.getRecords() != null) {
            for (Object row : result.getRecords()) {
                readRow.accept((JSONObject) row);
            }
        }
    }

    private static String quotedIn(Iterable<String> values) {
        List<String> quoted = new ArrayList<>();
        for (String value : values) {
            quoted.add(quote(value));
        }
        return String.join(",", quoted);
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "''") + "'";
    }
}
