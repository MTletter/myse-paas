package other.xsy.myse.apis.push;

import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.model.BatchOperateResult;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.model.XObject;
import other.xsy.myse.utils.SapBatchWrite;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** 报价和订单分批写入。只有订单主表使用管理员权限且更新允许部分成功。 */
public enum PushBatchWriter {
    ORDERS("MYSE-15", "订单", true),
    ORDER_LINES("MYSE-15", "明细", false),
    QUOTES("MYSE-14", "报价单", false),
    QUOTE_LINES("MYSE-14", "明细", false);

    static final int BATCH_SIZE = 200;
    private static final Logger logger = LoggerFactory.getLogger();
    private final String tag;
    private final String label;
    private final boolean admin;

    PushBatchWriter(String tag, String label, boolean admin) {
        this.tag = tag;
        this.label = label;
        this.admin = admin;
    }

    /** 仅成功行回调。结果数量不一致时仍保留已返回的 ID，但不能据此触发订单行订阅。 */
    @FunctionalInterface
    public interface OnSuccess<T> {
        void accept(T pending, Long id, boolean resultsAligned);
    }

    public <T> int write(List<T> pending, boolean insert, Function<T, XObject> record,
                         Function<T, String> key, OnSuccess<T> onSuccess) {
        String op = insert ? "insert" : "update";
        int failures = 0;
        for (int from = 0; from < pending.size(); from += BATCH_SIZE) {
            List<T> part = pending.subList(from, Math.min(from + BATCH_SIZE, pending.size()));
            List<XObject> records = new ArrayList<>(part.size());
            for (T item : part) {
                records.add(record.apply(item));
            }
            BatchOperateResult batch;
            try {
                batch = insert ? SapBatchWrite.insert(records, true, admin)
                        : SapBatchWrite.update(records, this == ORDERS, admin);
            } catch (Exception e) {
                logger.error(tag + " 批量" + op + label + "异常 条数=" + part.size() + " err=" + e.getMessage(), e);
                failures += part.size();
                continue;
            }
            boolean batchOk = batch != null && Boolean.TRUE.equals(batch.getSuccess());
            List<OperateResult> rows = batch == null ? null : batch.getOperateResults();
            boolean aligned = rows != null && rows.size() == part.size();
            int success = 0;
            for (int i = 0; i < part.size(); i++) {
                T item = part.get(i);
                OperateResult row = rows != null && i < rows.size() ? rows.get(i) : null;
                if (!batchOk || row == null || !Boolean.TRUE.equals(row.getSuccess())) {
                    String error = !batchOk ? (batch == null ? "批量" + op + "返回 null" : batch.getErrorMessage())
                            : (row == null ? "单条结果缺失" : row.getErrorMessage());
                    logger.error(tag + " " + label + op + "失败 " + key.apply(item) + " err=" + error);
                    continue;
                }
                Long id = insert ? row.getDataId() : records.get(i).getId();
                if (this == ORDERS || this == QUOTES) {
                    if (id == null) {
                        logger.error(tag + " " + label + op + "后未获取到 id " + key.apply(item));
                        continue;
                    }
                    records.get(i).setId(id);
                }
                onSuccess.accept(item, id, aligned);
                success++;
            }
            failures += part.size() - success;
            logger.info(tag + " 批量" + op + label + " 成功=" + success + "/" + part.size());
        }
        return failures;
    }
}
