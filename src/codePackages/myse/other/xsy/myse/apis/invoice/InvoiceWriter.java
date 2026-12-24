package other.xsy.myse.apis.invoice;

import other.xsy.myse.utils.SapBatchWrite;
import com.rkhd.platform.sdk.data.model.ProformaInvoice__c;
import com.rkhd.platform.sdk.data.model.ProformaInvoiceDetail__c;
import com.rkhd.platform.sdk.model.BatchOperateResult;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.model.XObject;
import com.rkhd.platform.sdk.service.XObjectService;

import java.util.*;

import other.xsy.myse.apis.*;

/** 批量写入和回写；保持原接口处理顺序与异常规则。 */
final class InvoiceWriter extends InvoiceSupport {
    private final InvoiceService context;

    InvoiceWriter(InvoiceService context) {
        this.context = context;
    }

    void batchUpsertMain(List<PreparedInvoice> prepared, RefCache cache) {
        List<PreparedInvoice> insTargets = new ArrayList<>();
        List<PreparedInvoice> updTargets = new ArrayList<>();
        for (PreparedInvoice p : prepared) {
            if (p.failed || p.isDelete || p.invoice == null) {
                continue;
            }
            if (p.isNew) {
                insTargets.add(p);
            } else {
                updTargets.add(p);
            }
        }

        // ===== 批量更新 =====
        for (int i = 0; i < updTargets.size(); i += BATCH_SIZE) {
            List<PreparedInvoice> part = updTargets.subList(i, Math.min(i + BATCH_SIZE, updTargets.size()));
            List<ProformaInvoice__c> objs = new ArrayList<>();
            for (PreparedInvoice p : part) {
                objs.add(p.invoice);
            }
            try {
                BatchOperateResult br = SapBatchWrite.update(objs, true, true);
                List<OperateResult> ops = br == null ? null : br.getOperateResults();
                for (int k = 0; k < part.size(); k++) {
                    OperateResult op = (ops != null && k < ops.size()) ? ops.get(k) : null;
                    if (op != null && Boolean.TRUE.equals(op.getSuccess())) {
                        part.get(k).invoiceId = part.get(k).invoice.getId();
                        part.get(k).result.put("invoiceId", String.valueOf(part.get(k).invoiceId));
                    } else {
                        String err = op == null ? "批量更新无返回" : op.getErrorMessage();
                        part.get(k).result.put("action", "error");
                        part.get(k).result.put("error", "更新形式发票失败: " + err);
                        logger.error("MYSE-16 批量更新形式发票失败 invNumber=" + part.get(k).invNumber
                                + " err=" + err);
                    }
                }
            } catch (Exception e) {
                logger.error("MYSE-16 批量更新形式发票异常", e);
                for (PreparedInvoice p : part) {
                    p.result.put("action", "error");
                    p.result.put("error", "批量更新异常: " + e.getMessage());
                }
            }
        }

        // ===== 批量插入 =====
        for (int i = 0; i < insTargets.size(); i += BATCH_SIZE) {
            List<PreparedInvoice> part = insTargets.subList(i, Math.min(i + BATCH_SIZE, insTargets.size()));
            List<ProformaInvoice__c> objs = new ArrayList<>();
            for (PreparedInvoice p : part) {
                objs.add(p.invoice);
            }
            try {
                BatchOperateResult br = SapBatchWrite.insert(objs, true, true);
                List<OperateResult> ops = br == null ? null : br.getOperateResults();
                for (int k = 0; k < part.size(); k++) {
                    OperateResult op = (ops != null && k < ops.size()) ? ops.get(k) : null;
                    if (op != null && Boolean.TRUE.equals(op.getSuccess()) && op.getDataId() != null) {
                        part.get(k).invoice.setId(op.getDataId());
                        part.get(k).invoiceId = op.getDataId();
                        part.get(k).result.put("invoiceId", String.valueOf(part.get(k).invoiceId));
                    } else {
                        String err = op == null ? "批量插入无返回" : op.getErrorMessage();
                        part.get(k).result.put("action", "error");
                        part.get(k).result.put("error", "保存形式发票失败: " + err);
                        logger.error("MYSE-16 批量插入形式发票失败 invNumber=" + part.get(k).invNumber
                                + " err=" + err);
                    }
                }
            } catch (Exception e) {
                logger.error("MYSE-16 批量插入形式发票异常", e);
                for (PreparedInvoice p : part) {
                    p.result.put("action", "error");
                    p.result.put("error", "批量插入异常: " + e.getMessage());
                }
            }
        }
        // ===== 新增结果 id 映射校验 =====
        // BatchOperateResult.getOperateResults() 按下标取 dataId，理论上与入参同序；
        // 但一旦顺序错位，明细会挂到别的发票上（静默数据错）。这里用 1 次按 name 的批量查询交叉核对。
        if (!insTargets.isEmpty()) {
            try {
                Set<String> names = new LinkedHashSet<>();
                for (PreparedInvoice p : insTargets) {
                    if (p.invoice != null && p.invoice.getName() != null) {
                        names.add(p.invoice.getName());
                    }
                }
                Map<String, Long> idByName = context.repository.batchResolveByField("proformaInvoice__c", "name", names);
                for (PreparedInvoice p : insTargets) {
                    if (p.invoice == null || p.invoice.getName() == null) {
                        continue;
                    }
                    Long realId = idByName.get(p.invoice.getName());
                    if (realId == null) {
                        logger.warn("MYSE-16 批量插入后未查到发票号 invNumber=" + p.invNumber + "（可能未落库）");
                    } else if (!realId.equals(p.invoiceId)) {
                        logger.warn("MYSE-16 批量插入 id 映射修正 invNumber=" + p.invNumber
                                + " 取值=" + p.invoiceId + " 实际=" + realId);
                        p.invoiceId = realId;
                        p.invoice.setId(realId);
                    }
                }
            } catch (Exception e) {
                logger.error("MYSE-16 批量插入 id 映射校验异常（不影响落库结果）", e);
            }
        }
        logger.info("MYSE-16 主记录批量落库完成: 新增=" + insTargets.size() + ", 更新=" + updTargets.size());
    }

    void batchSyncDetails(List<PreparedInvoice> prepared, RefCache cache) {
        // ===== 1) 批量删除旧明细 =====
        List<ProformaInvoiceDetail__c> toDelete = new ArrayList<>();
        for (PreparedInvoice p : prepared) {
            if (p.failed || p.isDelete || p.invoiceId == null) {
                continue;
            }
            List<Long> oldIds;
            if (p.isNew) {
                // 新建发票：id 刚生成，库里不可能有旧明细 → 不用查
                oldIds = Collections.emptyList();
            } else {
                oldIds = (cache != null && !cache.disabled)
                        ? cache.childIdsByInvoice.get(p.invoiceId) : null;
                if (oldIds == null) {
                    oldIds = context.repository.queryIds("SELECT id FROM proformaInvoiceDetail__c WHERE proformaInvoiceId__c = " + p.invoiceId);
                }
            }
            for (Long id : oldIds) {
                ProformaInvoiceDetail__c d = new ProformaInvoiceDetail__c();
                d.setId(id);
                toDelete.add(d);
            }
            p.deletedItemCount = oldIds.size();
        }
        int deleted = batchDeleteRecords(toDelete, "形式发票明细");

        // ===== 2) 批量插入新明细 =====
        List<ProformaInvoiceDetail__c> toInsert = new ArrayList<>();
        for (PreparedInvoice p : prepared) {
            if (p.failed || p.isDelete || p.invoiceId == null) {
                continue;
            }
            for (ProformaInvoiceDetail__c d : p.details) {
                d.setProformaInvoiceId__c(p.invoiceId);
                toInsert.add(d);
            }
        }
        int inserted = batchInsertRecords(toInsert, "形式发票明细");
        // 回填每单的明细条数（出参）
        for (PreparedInvoice p : prepared) {
            if (p.failed || p.isDelete || p.invoiceId == null) {
                continue;
            }
            p.insertedCount = p.details.size();
            p.result.put("invoiceId", String.valueOf(p.invoiceId));
            p.result.put("detailCount", p.insertedCount);
            p.result.put("deletedItemCount", p.deletedItemCount);
        }
        logger.info("MYSE-16 明细批量落库完成: 插入=" + inserted + ", 删除=" + deleted);
    }

    void batchDeleteInvoices(List<PreparedInvoice> prepared, RefCache cache) {
        List<PreparedInvoice> deletes = new ArrayList<>();
        for (PreparedInvoice p : prepared) {
            if (p.isDelete && !p.failed) {
                deletes.add(p);
            }
        }
        if (deletes.isEmpty()) {
            return;
        }
        // 1) 批量删明细
        List<ProformaInvoiceDetail__c> detailStubs = new ArrayList<>();
        for (PreparedInvoice p : deletes) {
            if (p.invoiceId == null) {
                p.result.put("deletedItemCount", 0);
                continue;
            }
            List<Long> oldIds = (cache != null && !cache.disabled)
                    ? cache.childIdsByInvoice.get(p.invoiceId) : null;
            if (oldIds == null) {
                oldIds = context.repository.queryIds("SELECT id FROM proformaInvoiceDetail__c WHERE proformaInvoiceId__c = " + p.invoiceId);
            }
            for (Long id : oldIds) {
                ProformaInvoiceDetail__c d = new ProformaInvoiceDetail__c();
                d.setId(id);
                detailStubs.add(d);
            }
            p.deletedItemCount = oldIds.size();
        }
        batchDeleteRecords(detailStubs, "形式发票明细");

        // 2) 批量删主记录
        List<ProformaInvoice__c> mainStubs = new ArrayList<>();
        for (PreparedInvoice p : deletes) {
            if (p.invoiceId == null) {
                continue;
            }
            ProformaInvoice__c stub = new ProformaInvoice__c();
            stub.setId(p.invoiceId);
            mainStubs.add(stub);
        }
        batchDeleteRecords(mainStubs, "形式发票");

        for (PreparedInvoice p : deletes) {
            p.result.put("action", "delete");
            p.result.put("deletedItemCount", p.deletedItemCount);
            if (p.invoiceId == null) {
                logger.info("MYSE-16 删除：未找到形式发票 invNumber=" + p.invNumber);
            } else {
                logger.info("MYSE-16 删除形式发票成功 invNumber=" + p.invNumber + ", 子明细=" + p.deletedItemCount);
            }
        }
    }

    <T extends XObject> int batchInsertRecords(List<T> list, String label) {
        return batchOperateRecords(list, label, true);
    }

    <T extends XObject> int batchDeleteRecords(List<T> stubs, String label) {
        return batchOperateRecords(stubs, label, false);
    }

    <T extends XObject> int batchOperateRecords(List<T> list, String label, boolean insert) {
        String action = insert ? "插入" : "删除";
        if (list == null || list.isEmpty()) {
            return 0;
        }
        int success = 0;
        for (int i = 0; i < list.size(); i += BATCH_SIZE) {
            List<T> part = new ArrayList<>(list.subList(i, Math.min(i + BATCH_SIZE, list.size())));
            try {
                BatchOperateResult br = insert ? SapBatchWrite.insert(part, true, true)
                        : XObjectService.instance().delete(part);
                List<OperateResult> ops = br == null ? null : br.getOperateResults();
                if (ops != null) {
                    for (OperateResult op : ops) {
                        if (op != null && Boolean.TRUE.equals(op.getSuccess())) {
                            success++;
                        } else if (op != null) {
                            logger.error("MYSE-16 批量" + action + label + "失败: " + op.getErrorMessage());
                        }
                    }
                }
            } catch (Exception e) {
                logger.error("MYSE-16 批量" + action + label + "异常: " + e.getMessage(), e);
            }
        }
        return success;
    }
}
