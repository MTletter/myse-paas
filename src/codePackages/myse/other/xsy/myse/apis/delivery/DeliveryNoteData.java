package other.xsy.myse.apis.delivery;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.Delivery__c;
import com.rkhd.platform.sdk.data.model.DeliveryDetail__c;
import com.rkhd.platform.sdk.data.model.PackingDetail__c;

/** 单次请求的预取缓存与单据处理状态，不保存跨请求业务数据。 */
public final class DeliveryNoteData {
    private DeliveryNoteData() {
    }
    public static class RefCache {
        /** delivery__c.delivery__c（DN 号） → id */
        Map<String, Long> deliveryByNo = new HashMap<>();
        /** saleorg__c.name（销售组织编号） → id */
        Map<String, Long> saleorgByName = new HashMap<>();
        /** account.kunnr__c（客户号，含去零/带零两种形式） → id */
        Map<String, Long> accountByKunnr = new HashMap<>();
        /** product.productCode__c（货号） → id */
        Map<String, Long> productByCode = new HashMap<>();
        /** order__c.orderNumberAutoGenerate__c（订单号） → id */
        Map<String, Long> orderByNo = new HashMap<>();
        /** region__c.provinceCode__c（省份代码） → provinceName__c */
        Map<String, String> provinceByCode = new HashMap<>();
        /** shippingPoint__c.name（发运地点代码，大写） → shipToDesc__c（发运地点描述） */
        Map<String, String> shippingPointByCode = new HashMap<>();
        /** orderId → (posicion__c → orderDetail__c.id) */
        Map<Long, Map<String, Long>> orderPosByOrder = new HashMap<>();
        /** 发货单 id → deliveryDetail__c 明细 id 列表 */
        Map<Long, List<Long>> detailIdsByDelivery = new HashMap<>();
        /** 发货单 id → packingDetail__c 明细 id 列表 */
        Map<Long, List<Long>> packingIdsByDelivery = new HashMap<>();
        /** 发货单 id → 其明细关联的订单明细 id 集合 */
        Map<Long, Set<Long>> linkedOrderDetailByDelivery = new HashMap<>();
        /** 删除留存快照：发货单 id → 主记录 JSON */
        Map<Long, String> deliverySnapshotJson = new HashMap<>();
        /** 删除留存快照：发货单 id → 明细 JSON 数组 */
        Map<Long, String> detailSnapshotJson = new HashMap<>();
        /** 删除留存快照：发货单 id → 装箱明细 JSON 数组 */
        Map<Long, String> packingSnapshotJson = new HashMap<>();
        /** 预取失败时置 true → 全部退化为逐条实时查询（保证功能不挂） */
        boolean disabled = false;
        /** 预取失败的「对象+字段」组合（key = entity#field） */
        Set<String> failedLookups = new HashSet<>();
        /** 本批受影响的订单明细 id（批次末尾统一批量重算已发货数量） */
        public Set<Long> affectedOrderDetailIds = new LinkedHashSet<>();

        void markFailed(String entity, String field) {
            failedLookups.add(entity + "#" + field);
        }

        /** 按对象+字段取对应的缓存 map；无对应缓存返回 null（调用方转实时查询）。 */
        Map<String, Long> mapFor(String entity, String field) {
            if ("product".equals(entity) && "productCode__c".equals(field)) {
                return productByCode;
            }
            if ("order__c".equals(entity) && "orderNumberAutoGenerate__c".equals(field)) {
                return orderByNo;
            }
            if ("delivery__c".equals(entity) && "delivery__c".equals(field)) {
                return deliveryByNo;
            }
            if ("saleorg__c".equals(entity) && "name".equals(field)) {
                return saleorgByName;
            }
            if ("account".equals(entity) && "kunnr__c".equals(field)) {
                return accountByKunnr;
            }
            return null;
        }
    }

    static final class DeliveryLine {
        final DeliveryDetail__c record;
        final String position;

        DeliveryLine(DeliveryDetail__c record, String position) {
            this.record = record;
            this.position = position;
        }
    }

    public static class PreparedDelivery {
        /** 处理结果（对外出参） */
        public JSONObject result = new JSONObject();
        /** 操作码：A/C/U = upsert，D = 删除 */
        String actionCode = "A";
        /** 交货单号 */
        String dnNumber;
        /** 是否删除类单据 */
        boolean isDelete = false;
        /** 是否新增（false = 更新） */
        boolean isNew = true;
        /** 解析失败（不参与落库） */
        boolean failed = false;
        /** 主记录对象（未落库） */
        Delivery__c delivery;
        /** 发货明细及用于装箱关联的 SAP 行项目号。 */
        List<DeliveryLine> lines = new ArrayList<>();
        /** 装箱明细（未落库，未设 delivery__c） */
        List<PackingDetail__c> packs = new ArrayList<>();
        /** 装箱明细 → SAP POSNR，用于关联本批插入的发货明细 ID。 */
        Map<PackingDetail__c, String> packPositions = new HashMap<>();
        /** 发货单 id（新增成功后回填） */
        Long deliveryId;
        /** 删除的子明细条数 */
        int deletedItemCount;
        /** 插入的发货明细条数 */
        int insertedLineCount;
        /** 插入的装箱明细条数 */
        int insertedPackCount;
        /** 本单受影响的订单明细 id（批次末尾统一重算已发货数量） */
        Set<Long> affectedOrderDetailIds = new LinkedHashSet<>();
    }
}
