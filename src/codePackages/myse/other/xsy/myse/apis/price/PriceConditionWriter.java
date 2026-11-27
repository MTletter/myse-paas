package other.xsy.myse.apis.price;

import com.rkhd.platform.sdk.model.BatchOperateResult;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.service.XObjectService;
import com.rkhd.platform.sdk.data.model.ProductPrice__c;

import java.util.List;

import other.xsy.myse.apis.*;

/** 批量写入和回写；保持原接口处理顺序与异常规则。 */
final class PriceConditionWriter extends PriceConditionSupport {
    private final PriceConditionService context;

    PriceConditionWriter(PriceConditionService context) {
        this.context = context;
    }

    int batchWrite(List<ProductPrice__c> objs, boolean isInsert) {
        String opName = isInsert ? "insert" : "update";
        int fail = 0;
        if (objs.isEmpty()) {
            return fail;
        }
        for (int from = 0; from < objs.size(); from += WRITE_BATCH_SIZE) {
            List<ProductPrice__c> part = objs.subList(from, Math.min(from + WRITE_BATCH_SIZE, objs.size()));
            BatchOperateResult br;
            try {
                br = isInsert
                        ? XObjectService.instance().insert(part, true)
                        : XObjectService.instance().update(part);
            } catch (Exception e) {
                logger.error(TAG + " 批量" + opName + "异常 from=" + from + " 条数=" + part.size() + " err=" + e.getMessage(), e);
                fail += part.size();
                continue;
            }
            boolean batchOk = br != null && Boolean.TRUE.equals(br.getSuccess());
            List<OperateResult> ops = br == null ? null : br.getOperateResults();
            int ok = 0;
            for (int k = 0; k < part.size(); k++) {
                OperateResult r = (ops != null && k < ops.size()) ? ops.get(k) : null;
                if (batchOk && r != null && Boolean.TRUE.equals(r.getSuccess())) {
                    ok++;
                } else {
                    String err = !batchOk
                            ? (br == null ? "批量" + opName + "返回 null" : br.getErrorMessage())
                            : (r == null ? "单条结果缺失" : r.getErrorMessage());
                    logger.error(TAG + " " + opName + "失败 idoc=" + part.get(k).getIdoc__c() + " err=" + err);
                }
            }
            fail += part.size() - ok;
            logger.info(TAG + " 批量" + opName + " 成功=" + ok + "/" + part.size());
        }
        return fail;
    }
}
