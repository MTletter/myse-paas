package other.myse.general.api.pa;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static other.myse.general.api.pa.PaQueryJson.text;
import static other.myse.general.api.pa.PaQueryJson.visitObjects;
import static other.myse.general.api.pa.PaQueryRepository.BOX_PACK_TYPE;

/** 保留 SAP 价格货期结果，并用 CRM 数据补充发运地点和 productInfo。 */
public final class PaQueryEnricher {

    private static final Logger logger = LoggerFactory.getLogger();
    private static final String CATALOG_NUMBER = "CATALOGNUMBER";
    private static final String SALES_ORG_UNIT = "salesUnit__c";
    private static final String SHIPPING_POINT = "WAREHOUSELOCATIONNAME";
    private static final String PAYMENT_FIELD = "productCategoryGroup__c";
    private static final String DEFAULT_PAYMENT_DESCRIPTION = "非预付款";

    private final PaQueryRepository repository = new PaQueryRepository();

    public void enrich(JSONObject sapResult, JSONObject request) {
        LookupKeys keys = collectLookupKeys(sapResult);
        enrichShippingPoints(sapResult, keys.shippingPoints);

        Map<String, JSONObject> products = repository.findProducts(keys.catalogNumbers);
        Set<String> productIds = collectProductIds(products);
        String salesOrg = request.getJSONObject("HEADER_IN").getString("COMPANYCODE");
        Map<String, JSONArray> orgs = repository.findProductOrgs(productIds, salesOrg);
        Set<String> salesUnits = new LinkedHashSet<>();
        Set<String> weightUnits = new LinkedHashSet<>();
        for (JSONObject product : products.values()) {
            JSONArray productOrgs = orgs.get(text(product, "id"));
            addIfPresent(salesUnits, salesOrgField(productOrgs, text(product, "unit"), SALES_ORG_UNIT));
            addIfPresent(weightUnits, text(product, "weightUnit__c"));
        }
        Map<String, JSONObject> packs = repository.findPacks(productIds, salesUnits);
        Set<String> unitCodes = new LinkedHashSet<>(salesUnits);
        unitCodes.addAll(weightUnits);
        Map<String, String> unitNames = repository.findUnitNames(unitCodes);
        Set<String> missingUnits = new LinkedHashSet<>(unitCodes);
        missingUnits.removeAll(unitNames.keySet());
        if (!missingUnits.isEmpty()) {
            logger.warn("PaQuery 单位转换未匹配，保留 ISO, codes=" + missingUnits);
        }

        ProductLookups lookups = new ProductLookups(products, packs, orgs, loadFamilies(products, orgs),
                loadPaymentDescriptions(products, orgs), unitNames);
        FillStats stats = new FillStats();
        visitObjects(sapResult, true, row -> fillProductInfo(row, lookups, stats));
        logger.info("PaQuery 产品补充完成, salesOrg=" + salesOrg + ", catalogCount=" + keys.catalogNumbers.size()
                + ", productCount=" + products.size() + ", packCount=" + packs.size() + ", orgProductCount=" + orgs.size()
                + ", filledRows=" + stats.filledRows + ", missingProduct=" + stats.missingProduct
                + ", missingPack=" + stats.missingPack + ", missingMoq=" + stats.missingMoq
                + ", missingMpg=" + stats.missingMpg + ", missingFamily=" + stats.missingFamily
                + ", missingPaymentDescription=" + stats.missingPaymentDescription
                + ", unitCount=" + unitCodes.size() + ", matchedUnitCount=" + unitNames.size());
    }

    private static LookupKeys collectLookupKeys(JSONObject sapResult) {
        LookupKeys keys = new LookupKeys();
        visitObjects(sapResult, false, row -> {
            addIfPresent(keys.catalogNumbers, text(row, CATALOG_NUMBER));
            addIfPresent(keys.shippingPoints, text(row, SHIPPING_POINT));
        });
        return keys;
    }

    private void enrichShippingPoints(JSONObject sapResult, Set<String> codes) {
        Map<String, String> descriptions = repository.findShippingPoints(codes);
        Set<String> missingCodes = new LinkedHashSet<>(codes);
        missingCodes.removeAll(descriptions.keySet());
        if (!missingCodes.isEmpty()) {
            String sample = missingCodes.toString();
            if (sample.length() > 500) {
                sample = sample.substring(0, 500) + "...";
            }
            logger.warn("PaQuery 发运地点未匹配, missingCount=" + missingCodes.size() + ", codes=" + sample);
        }
        if (descriptions.isEmpty()) {
            return;
        }
        // 保持原返回约定：原字段放描述，派生字段放 SAP 原编码。未命中时保留原值。
        visitObjects(sapResult, false, row -> {
            String code = text(row, SHIPPING_POINT);
            String description = descriptions.get(code);
            if (description != null) {
                row.put("WAREHOUSELOCATIONNAMEDESC", code);
                row.put(SHIPPING_POINT, description);
            }
        });
        logger.info("PaQuery 发运地点补充完成, codeCount=" + codes.size() + ", matchedCount=" + descriptions.size());
    }

    private FamilyLookups loadFamilies(Map<String, JSONObject> products, Map<String, JSONArray> orgs) {
        Map<String, String> mpgByProductId = new HashMap<>();
        Map<String, String> lineByProductId = new HashMap<>();
        for (JSONObject product : products.values()) {
            String productId = text(product, "id");
            if (productId.isEmpty()) {
                continue;
            }
            String mpg = salesOrgField(orgs.get(productId), text(product, "unit"), "materialPriceGroup__c");
            if (!mpg.isEmpty()) {
                mpgByProductId.put(productId, mpg);
            }
            String line = text(product, "matkl__c");
            if (!line.isEmpty()) {
                lineByProductId.put(productId, line);
            }
        }

        // Family 只查询同时有 MPG 和产品线的产品，匹配键为 MPG + matkl__c。
        Set<String> mpgs = new LinkedHashSet<>();
        Set<String> lines = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : mpgByProductId.entrySet()) {
            String line = lineByProductId.get(entry.getKey());
            if (line != null) {
                mpgs.add(entry.getValue());
                lines.add(line);
            }
        }
        return new FamilyLookups(mpgByProductId, repository.findFamilies(mpgs, lines));
    }

    private Map<String, String> loadPaymentDescriptions(Map<String, JSONObject> products, Map<String, JSONArray> orgs) {
        Set<String> paymentNames = new LinkedHashSet<>();
        for (JSONObject product : products.values()) {
            JSONArray productOrgs = orgs.get(text(product, "id"));
            addIfPresent(paymentNames, salesOrgField(productOrgs, text(product, "unit"), PAYMENT_FIELD));
        }
        return repository.findPaymentDescriptions(paymentNames);
    }

    private static void fillProductInfo(JSONObject row, ProductLookups lookups, FillStats stats) {
        String catalogNumber = text(row, CATALOG_NUMBER);
        if (catalogNumber.isEmpty()) {
            return;
        }
        JSONObject product = lookups.products.get(catalogNumber);
        if (product == null) {
            stats.missingProduct++;
            return;
        }

        JSONObject productInfo = new JSONObject();
        productInfo.putAll(product);
        // 重量与单位均取产品，拼接转换后的 MU，沿用已有 weightUnit__c 返回字段。
        String weight = text(product, "weight__c");
        String weightUnit = text(product, "weightUnit__c");
        productInfo.remove("weight__c");
        if (!weight.isEmpty() || !weightUnit.isEmpty()) {
            productInfo.put("weightUnit__c", weight + lookups.unitNames.getOrDefault(weightUnit, weightUnit));
        }
        String productId = text(product, "id");
        String productUnit = text(product, "unit");
        JSONArray orgs = productId.isEmpty() ? null : lookups.orgs.get(productId);
        String salesUnit = salesOrgField(orgs, productUnit, SALES_ORG_UNIT);
        productInfo.put(SALES_ORG_UNIT, lookups.unitNames.getOrDefault(salesUnit, salesUnit));
        String deliveryUnit = salesOrgField(orgs, productUnit, "deliveryUnit__c");
        addPackInfo(productInfo, productId, salesUnit, deliveryUnit, lookups.packs, stats);
        addSalesOrgInfo(productInfo, productId, productUnit, orgs, lookups, stats);
        row.put("productInfo", productInfo);
        stats.filledRows++;
    }

    private static void addPackInfo(JSONObject productInfo, String productId, String salesUnit,
                                    String deliveryUnit, Map<String, JSONObject> packs, FillStats stats) {
        // 整包装固定取 BOX，订单包装匹配产品销售组织的 salesUnit__c。
        JSONObject box = productId.isEmpty() ? null : packs.get(productId + "|" + BOX_PACK_TYPE);
        if (box != null) {
            productInfo.put("boxPackageQuantity__c", box.get("packageQuantity__c"));
        }
        productInfo.put("deliveryUnit__c", deliveryUnit);

        JSONObject pack = productId.isEmpty() || salesUnit.isEmpty() ? null : packs.get(productId + "|" + salesUnit);
        if (pack == null) {
            stats.missingPack++;
            return;
        }
        // 每行独立拷贝包装对象，避免 Fastjson 对重复产品输出 $ref。
        JSONObject packInfo = JSON.parseObject(pack.toJSONString());
        // 兼容现有页面读取路径，最小包装数量统一取产品销售组织的交货单位。
        packInfo.put("packageDescription__c", deliveryUnit);
        productInfo.put("packInfo", packInfo);
    }

    private static void addSalesOrgInfo(JSONObject productInfo, String productId, String productUnit,
                                        JSONArray orgs, ProductLookups lookups, FillStats stats) {
        String moq = salesOrgField(orgs, productUnit, "moq__c");
        if (moq.isEmpty()) {
            stats.missingMoq++;
        }
        productInfo.put("moq", moq);
        productInfo.put("moq__c", moq);

        String mpg = lookups.families.mpgByProductId.getOrDefault(productId, "");
        if (mpg.isEmpty()) {
            stats.missingMpg++;
        }
        productInfo.put("mpg", mpg);

        String line = text(productInfo, "matkl__c");
        String family = mpg.isEmpty() || line.isEmpty() ? ""
                : lookups.families.names.getOrDefault(mpg + "|" + line, "");
        if (family.isEmpty()) {
            stats.missingFamily++;
        }
        productInfo.put("family", family);

        String paymentName = salesOrgField(orgs, productUnit, PAYMENT_FIELD);
        String paymentDescription = lookups.paymentDescriptions.get(paymentName);
        if (paymentDescription == null) {
            if (!paymentName.isEmpty()) {
                stats.missingPaymentDescription++;
            }
            paymentDescription = DEFAULT_PAYMENT_DESCRIPTION;
        }
        productInfo.put(PAYMENT_FIELD, paymentDescription);
    }

    /** 每个字段单独匹配：优先产品单位相同的非空值，否则取第一条非空值。 */
    private static String salesOrgField(JSONArray orgs, String productUnit, String field) {
        if (orgs == null) {
            return "";
        }
        String fallback = "";
        for (int i = 0; i < orgs.size(); i++) {
            JSONObject org = orgs.getJSONObject(i);
            String value = text(org, field);
            if (value.isEmpty()) {
                continue;
            }
            if (!productUnit.isEmpty() && productUnit.equalsIgnoreCase(text(org, SALES_ORG_UNIT))) {
                return value;
            }
            if (fallback.isEmpty()) {
                fallback = value;
            }
        }
        return fallback;
    }

    private static Set<String> collectProductIds(Map<String, JSONObject> products) {
        Set<String> ids = new LinkedHashSet<>();
        for (JSONObject product : products.values()) {
            addIfPresent(ids, text(product, "id"));
        }
        return ids;
    }

    private static void addIfPresent(Set<String> values, String value) {
        if (!value.isEmpty()) {
            values.add(value);
        }
    }

    private static final class LookupKeys {
        final Set<String> catalogNumbers = new LinkedHashSet<>();
        final Set<String> shippingPoints = new LinkedHashSet<>();
    }

    private static final class ProductLookups {
        final Map<String, JSONObject> products;
        final Map<String, JSONObject> packs;
        final Map<String, JSONArray> orgs;
        final FamilyLookups families;
        final Map<String, String> paymentDescriptions;
        final Map<String, String> unitNames;

        ProductLookups(Map<String, JSONObject> products, Map<String, JSONObject> packs,
                       Map<String, JSONArray> orgs, FamilyLookups families, Map<String, String> paymentDescriptions,
                       Map<String, String> unitNames) {
            this.products = products;
            this.packs = packs;
            this.orgs = orgs;
            this.families = families;
            this.paymentDescriptions = paymentDescriptions;
            this.unitNames = unitNames;
        }
    }

    private static final class FamilyLookups {
        final Map<String, String> mpgByProductId;
        final Map<String, String> names;

        FamilyLookups(Map<String, String> mpgByProductId, Map<String, String> names) {
            this.mpgByProductId = mpgByProductId;
            this.names = names;
        }
    }

    private static final class FillStats {
        int filledRows;
        int missingProduct;
        int missingPack;
        int missingMoq;
        int missingMpg;
        int missingFamily;
        int missingPaymentDescription;
    }
}
