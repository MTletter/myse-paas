package other.xsy.myse.apis.customer;

import com.rkhd.platform.sdk.api.annotations.*;
import com.rkhd.platform.sdk.data.model.ShipToParty__c;
import com.rkhd.platform.sdk.model.BatchOperateResult;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.model.XObject;
import com.rkhd.platform.sdk.service.XObjectService;

import java.util.ArrayList;
import java.util.List;

import other.xsy.myse.apis.*;

/** 批量写入和回写；保持原接口处理顺序与异常规则。 */
final class CustomerMasterWriter extends CustomerMasterSupport {
    private final CustomerMasterService context;

    CustomerMasterWriter(CustomerMasterService context) {
        this.context = context;
    }

    <T extends XObject> int batchInsert(List<T> list, String label) {
        if (list == null || list.isEmpty()) {
            return 0;
        }
        int success = 0;
        for (int i = 0; i < list.size(); i += BATCH_SIZE) {
            List<T> part = new ArrayList<>(list.subList(i, Math.min(i + BATCH_SIZE, list.size())));
            try {
                BatchOperateResult br = XObjectService.instance().insert(part, true,true);
                List<OperateResult> ops = br == null ? null : br.getOperateResults();
                if (ops != null) {
                    for (OperateResult op : ops) {
                        if (op != null && Boolean.TRUE.equals(op.getSuccess())) {
                            success++;
                        } else if (op != null) {
                            logger.error("MYSE-13 插入" + label + "失败: " + op.getErrorMessage());
                        }
                    }
                }
            } catch (Exception e) {
                logger.error("MYSE-13 批量插入" + label + "异常: " + e.getMessage(), e);
            }
        }
        return success;
    }

    <T extends XObject> int batchDeleteStubs(List<T> stubs, String label) {
        if (stubs == null || stubs.isEmpty()) {
            return 0;
        }
        int deleted = 0;
        for (int i = 0; i < stubs.size(); i += BATCH_SIZE) {
            List<T> part = new ArrayList<>(stubs.subList(i, Math.min(i + BATCH_SIZE, stubs.size())));
            try {
                BatchOperateResult br = XObjectService.instance().delete(part,true);
                List<OperateResult> ops = br == null ? null : br.getOperateResults();
                if (ops != null) {
                    for (OperateResult op : ops) {
                        if (op != null && Boolean.TRUE.equals(op.getSuccess())) {
                            deleted++;
                        } else if (op != null) {
                            logger.error("MYSE-13 删除" + label + "失败: " + op.getErrorMessage());
                        }
                    }
                }
            } catch (Exception e) {
                logger.error("MYSE-13 批量删除" + label + "异常: " + e.getMessage(), e);
            }
        }
        logger.info("MYSE-13 删除" + label + "成功 数量=" + deleted);
        return deleted;
    }

    <T extends XObject> int batchUpdate(List<T> list, String label) {
        if (list == null || list.isEmpty()) {
            return 0;
        }
        int success = 0;
        for (int i = 0; i < list.size(); i += BATCH_SIZE) {
            List<T> part = new ArrayList<>(list.subList(i, Math.min(i + BATCH_SIZE, list.size())));
            try {
                BatchOperateResult br = XObjectService.instance().update(part);
                List<OperateResult> ops = br == null ? null : br.getOperateResults();
                if (ops != null) {
                    for (OperateResult op : ops) {
                        if (op != null && Boolean.TRUE.equals(op.getSuccess())) {
                            success++;
                        } else if (op != null) {
                            logger.error("MYSE-13 更新" + label + "失败: " + op.getErrorMessage());
                        }
                    }
                }
            } catch (Exception e) {
                logger.error("MYSE-13 批量更新" + label + "异常: " + e.getMessage(), e);
            }
        }
        logger.info("MYSE-13 更新" + label + "成功 数量=" + success);
        return success;
    }

    int batchMarkDeleted(List<Long> ids, String label) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        List<ShipToParty__c> stubs = new ArrayList<>();
        for (Long id : ids) {
            ShipToParty__c stub = new ShipToParty__c();
            stub.setId(id);
            stub.setAttribute("isDeleted__c", 1);
            stubs.add(stub);
        }
        return batchUpdate(stubs, label + "(标记删除)");
    }
}
