package other.xsy.myse.schedules;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.ProformaInvoice__c;
import com.rkhd.platform.sdk.exception.ApiEntityServiceException;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.model.BatchOperateResult;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.model.XObject;
import com.rkhd.platform.sdk.service.XObjectService;
import com.rkhd.platform.sdk.service.XoqlService;
import com.rkhd.platform.sdk.task.BatchJobPro;
import com.rkhd.platform.sdk.task.param.BatchJobData;
import com.rkhd.platform.sdk.task.param.BatchJobDataBuilder;
import com.rkhd.platform.sdk.task.param.BatchJobParam;
import com.rkhd.platform.sdk.task.param.PrepareParam;
import other.xsy.myse.utils.JsonValues;
import other.xsy.myse.utils.SapReferenceQuery;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Myse16 先于发货单到达时，按发票头保存的 SAP 发货单号补齐关联。 */
public class InvoiceDeliveryBatchJob implements BatchJobPro<XObject> {
    static final int BATCH_SIZE = 100;
    private static final int PAGE_SIZE = 300;
    private static final Logger logger = LoggerFactory.getLogger();
    private static final String TAG = "MYSE-16 形式发票发货单补偿";
    private static final String PENDING = "SELECT id, delivery__c FROM proformaInvoice__c"
            + " WHERE deliveryNoteId__c IS NULL AND delivery__c IS NOT NULL";

    @Override
    public BatchJobData prepare(PrepareParam param) {
        logger.info(TAG + " 开始扫描: " + PENDING);
        return new BatchJobDataBuilder().setAdmin(true).setApiKey("proformaInvoice__c")
                .setSql(PENDING).buildQueryData();
    }

    @Override
    public void execute(List<XObject> invoices, BatchJobParam param) {
        if (invoices == null || invoices.isEmpty()) {
            return;
        }
        String tag = TAG + " jobId=" + param.getBatchJobId();
        Map<Long, String> numbers = new LinkedHashMap<>();
        for (XObject invoice : invoices) {
            String number = JsonValues.trimToNull(invoice.getAttribute("delivery__c"));
            if (invoice.getId() != null && number != null) {
                numbers.put(invoice.getId(), number);
            }
        }
        try {
            int valid = numbers.size();
            // 与 Myse16 一致：单号保留前导零，同号取 id 最小的一条。
            Map<String, Long> deliveries = SapReferenceQuery.resolveByField("delivery__c", "delivery__c",
                    new LinkedHashSet<>(numbers.values()), BATCH_SIZE, this::queryRows,
                    (row, key) -> row.getLong(key));
            numbers.values().removeIf(number -> !deliveries.containsKey(number));
            List<ProformaInvoice__c> updates = new ArrayList<>();
            if (!numbers.isEmpty()) {
                // 排队期间 SAP 可能已重推发票，复查关联和文本后再写入。
                String sql = PENDING + " AND id IN (" + SapReferenceQuery.joinIds(numbers.keySet()) + ")";
                for (JSONObject row : queryRows(sql)) {
                    Long id = row.getLong("id");
                    String number = numbers.get(id);
                    if (number == null || !number.equals(JsonValues.trimToNull(row.getString("delivery__c")))) {
                        continue;
                    }
                    ProformaInvoice__c patch = new ProformaInvoice__c();
                    patch.setId(id);
                    patch.setDeliveryNoteId__c(deliveries.get(number));
                    updates.add(patch);
                }
            }
            int updated = updateInvoices(tag, updates, numbers);
            logger.info(tag + " 本批扫描=" + invoices.size() + " 未匹配=" + (valid - numbers.size()) + " 匹配=" + numbers.size()
                    + " 复查跳过=" + (numbers.size() - updates.size()) + " 成功=" + updated
                    + " 失败=" + (updates.size() - updated));
        } catch (Exception e) {
            logger.error(tag + " 批次执行失败，待下次补偿", e);
            throw new IllegalStateException(e);
        }
    }

    private List<JSONObject> queryRows(String sql) {
        List<JSONObject> rows = new ArrayList<>();
        try {
            for (int offset = 0; ; offset += PAGE_SIZE) {
                QueryResult<JSONObject> result = XoqlService.instance()
                        .query(sql + " ORDER BY id LIMIT " + offset + ", " + PAGE_SIZE, true);
                if (result == null || Boolean.FALSE.equals(result.getSuccess())) {
                    throw new IllegalStateException("形式发票补偿查询失败: "
                            + (result == null ? "无返回" : result.getErrorMessage()));
                }
                List<JSONObject> page = result.getRecords();
                if (page == null || page.isEmpty()) {
                    return rows;
                }
                rows.addAll(page);
                if (page.size() < PAGE_SIZE) {
                    return rows;
                }
            }
        } catch (ApiEntityServiceException e) {
            throw new IllegalStateException("形式发票补偿查询失败", e);
        }
    }

    private int updateInvoices(String tag, List<ProformaInvoice__c> updates, Map<Long, String> numbers)
            throws ApiEntityServiceException {
        if (updates.isEmpty()) {
            return 0;
        }
        BatchOperateResult batch = XObjectService.instance().update(updates, true, true);
        List<OperateResult> results = batch == null ? null : batch.getOperateResults();
        int updated = 0;
        for (int i = 0; i < updates.size(); i++) {
            ProformaInvoice__c invoice = updates.get(i);
            OperateResult result = results != null && i < results.size() ? results.get(i) : null;
            String detail = " invoiceId=" + invoice.getId() + " deliveryNo=" + numbers.get(invoice.getId())
                    + " deliveryId=" + invoice.getDeliveryNoteId__c();
            if (result != null && Boolean.TRUE.equals(result.getSuccess())) {
                updated++;
                logger.info(tag + " 回填成功" + detail);
            } else {
                logger.error(tag + " 回填失败" + detail + " err=" + (result == null ? "缺少结果" : result.getErrorMessage()));
            }
        }
        return updated;
    }

    @Override
    public void finish(BatchJobParam param) {
        logger.info(TAG + " 批处理结束 jobId=" + param.getBatchJobId());
    }
}
