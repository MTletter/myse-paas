package other.xsy.myse.apis.customer;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.api.annotations.*;
import com.rkhd.platform.sdk.data.model.Account;
import com.rkhd.platform.sdk.data.model.AccountSalesOrg__c;
import com.rkhd.platform.sdk.data.model.Department;
import com.rkhd.platform.sdk.data.model.ShipToParty__c;
import com.rkhd.platform.sdk.model.BatchOperateResult;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.service.XObjectService;
import other.xsy.myse.utils.HttpUtil;

import static other.xsy.myse.utils.JsonValues.trimToNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import other.xsy.myse.apis.*;

/** 请求处理阶段编排；保持原接口处理顺序与异常规则。 */
public class CustomerMasterService extends CustomerMasterSupport {
    final CustomerMasterRepository repository = new CustomerMasterRepository(this);
    final CustomerMasterMapper mapper = new CustomerMasterMapper(this);
    final CustomerMasterWriter writer = new CustomerMasterWriter(this);

    public String execute(String body) {
        try {
            if (body == null || body.isEmpty()) {
                return HttpUtil.fail("PARAM_EMPTY", "请求体不能为空").toJSONString();
            }

            JSONObject requestBody = JSON.parseObject(body);
            // 大报文（50 条客户）不再整包打日志，只记条数，避免日志序列化耗时与日志膨胀
            JSONArray custArray = requestBody.getJSONArray("CUST");
            if (custArray == null || custArray.isEmpty()) {
                return HttpUtil.fail("PARAM_ERROR", "CUST 数组不能为空").toJSONString();
            }
            logger.info("MYSE-13 客户主数据推送: total=" + custArray.size());

            List<String> successes = new ArrayList<>();
            List<String> failures = new ArrayList<>();

            // ===== Phase 1: 收集 KUNNR，剔除空值/重复，批量预查已有账户 =====
            List<JSONObject> validCusts = new ArrayList<>();
            List<String> kunnrs = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < custArray.size(); i++) {
                JSONObject cust = custArray.getJSONObject(i);

                String kunnr = trimToNull(cust.getString("KUNNR"));
                if (kunnr == null) {
                    failures.add("index=" + i + ": KUNNR 不能为空");
                    continue;
                }
                if (!seen.add(kunnr)) {
                    failures.add("KUNNR=" + kunnr + ": 本批次重复推送，仅处理首条");
                    continue;
                }
                validCusts.add(cust);
                kunnrs.add(kunnr);

                if(cust.getJSONArray("Partny_function")!=null) {
                    for (Object partnyFunction : cust.getJSONArray("Partny_function")) {
                        JSONObject partny=(JSONObject) partnyFunction;
                        kunnrs.add(partny.getString("F_KUNNR"));
                    }
                }
            }

            Map<String, Long> accountIdByKunnr = repository.findAccountIdsByKunnrs(kunnrs);

            // ===== Phase 2: 构建账户对象（新/旧两组），单条校验失败不影响其他 =====
            List<Account> toInsert = new ArrayList<>();
            List<Account> toUpdate = new ArrayList<>();
            List<String> insertKunnrs = new ArrayList<>();
            List<String> updateKunnrs = new ArrayList<>();
            for (JSONObject cust : validCusts) {
                String kunnr = trimToNull(cust.getString("KUNNR"));
                Long existingId = accountIdByKunnr.get(kunnr);
                try {
                    Account account = mapper.buildAccount(cust, existingId);
                    if (existingId != null) {
                        toUpdate.add(account);
                        updateKunnrs.add(kunnr);
                    } else {
                        toInsert.add(account);
                        insertKunnrs.add(kunnr);
                    }
                } catch (Exception e) {
                    failures.add("KUNNR=" + kunnr + ": " + e.getMessage());
                }
            }

            // ===== Phase 3: 批量写账户 =====
            // 新建：一批 insert(List)，逐条归集 dataId；首次推送成功 → 同步创建外部部门 department
            List<Department> deptsToInsert = new ArrayList<>();
            if (!toInsert.isEmpty()) {
                BatchOperateResult br = null;
                try {
                    br = XObjectService.instance().insert(toInsert, true,true);
                } catch (Exception e) {
                    logger.error("MYSE-13 批量新建客户异常", e);
                }
                Long busiType = resolveBusinessType("department");

                List<OperateResult> ops = br == null ? null : br.getOperateResults();
                for (int i = 0; i < toInsert.size(); i++) {
                    OperateResult op = (ops != null && i < ops.size()) ? ops.get(i) : null;
                    if (op != null && Boolean.TRUE.equals(op.getSuccess()) && op.getDataId() != null) {
                        accountIdByKunnr.put(insertKunnrs.get(i), op.getDataId());
                        successes.add("KUNNR=" + insertKunnrs.get(i) + " -> accountId=" + op.getDataId());
                        // 首次推送（创建）成功 → 同步创建外部部门
                        deptsToInsert.add(mapper.buildFirstPushDepartment(
                                toInsert.get(i), insertKunnrs.get(i), op.getDataId(),busiType));
                    } else {
                        String errMsg = op == null ? "批量结果缺失" : op.getErrorMessage();
                        failures.add("KUNNR=" + insertKunnrs.get(i) + ": 保存客户失败: " + errMsg);
                    }
                }
            }
            // 更新：一批 update(List)
            if (!toUpdate.isEmpty()) {
                BatchOperateResult br = null;
                try {
                    br = XObjectService.instance().update(toUpdate);
                } catch (Exception e) {
                    logger.error("MYSE-13 批量更新客户异常", e);
                }
                List<OperateResult> ops = br == null ? null : br.getOperateResults();
                for (int i = 0; i < toUpdate.size(); i++) {
                    OperateResult op = (ops != null && i < ops.size()) ? ops.get(i) : null;
                    if (op == null || Boolean.TRUE.equals(op.getSuccess())) {
                        successes.add("KUNNR=" + updateKunnrs.get(i) + " -> accountId=" + accountIdByKunnr.get(updateKunnrs.get(i)));
                    } else {
                        logger.info("更新客户失败:"+op.getErrorMessage());
                        failures.add("KUNNR=" + updateKunnrs.get(i) + ": 更新客户失败: " + op.getErrorMessage());
                        // 主记录更新失败则不再同步其子记录，保持数据一致
                        accountIdByKunnr.remove(updateKunnrs.get(i));
                    }
                }
            }

            // ===== Phase 4: 批量删除旧客户销售组织（accountSalesOrg__c 仍为整组替换） =====
            // 注意：发货地址 shipToParty__c【不再整组删除】，改为按 (账户 + F_KUNNR) 匹配更新，见 Phase 5/6
            List<Long> allAccountIds = new ArrayList<>(new LinkedHashSet<>(accountIdByKunnr.values()));
            if (!allAccountIds.isEmpty()) {
                try {
                    List<Long> oldOrgIds = flatten(repository.querySubIdsByAccountIds("accountSalesOrg__c", allAccountIds));
                    writer.batchDeleteStubs(orgStubs(oldOrgIds), "旧客户销售组织");
                } catch (Exception e) {
                    logger.error("MYSE-13 批量删除旧客户销售组织失败", e);
                }
            }

            // ===== Phase 5: 预查已有发货地址（按 账户+F_KUNNR 建索引）+ 构建新增/更新记录 =====
            // key = accountId + "#" + F_KUNNR（kunnr__c），value = 该键下已有记录 id（升序）
            Map<String, List<Long>> existingSpByKey = repository.queryExistingShipToParties(allAccountIds);
            Set<String> matchedSpKeys = new LinkedHashSet<>();
            List<Long> spIdsToMarkDeleted = new ArrayList<>();   // 重复/SAP 未下发的旧记录 → 标记删除

            List<AccountSalesOrg__c> orgsToInsert = new ArrayList<>();
            List<ShipToParty__c> spsToInsert = new ArrayList<>();
            List<ShipToParty__c> spsToUpdate = new ArrayList<>();
            for (JSONObject cust : validCusts) {
                String kunnr = trimToNull(cust.getString("KUNNR"));
                Long accountId = accountIdByKunnr.get(kunnr);
                if (accountId == null) {
                    continue; // 主记录失败的客户跳过子表
                }
                try {
                    orgsToInsert.addAll(mapper.buildSalesOrgs(accountId, cust));
                } catch (Exception e) {
                    logger.error("MYSE-13 构建客户销售组织失败 KUNNR=" + kunnr, e);
                }
                try {
                    for (ShipToParty__c sp : mapper.buildShipToParties(accountId, cust, accountIdByKunnr,
                            existingSpByKey, matchedSpKeys, spIdsToMarkDeleted)) {
                        // 构建时命中已有记录会回填 id → 有 id 走更新，无 id 走新增
                        if (sp.getId() != null) {
                            spsToUpdate.add(sp);
                        } else {
                            spsToInsert.add(sp);
                        }
                    }
                } catch (Exception e) {
                    logger.error("MYSE-13 构建发货地址失败 KUNNR=" + kunnr, e);
                }
            }

            // SAP 本次未下发的已有发货地址 → 标记删除（不物理删除）
            for (Map.Entry<String, List<Long>> e : existingSpByKey.entrySet()) {
                if (!matchedSpKeys.contains(e.getKey())) {
                    spIdsToMarkDeleted.addAll(e.getValue());
                }
            }

            // ===== Phase 6: 批量写子记录 =====
            // 外部部门：仅首次推送新建客户时创建（Phase 3 已收集），失败不影响主流程
            int deptCount = writer.batchInsert(deptsToInsert, "外部部门");
            int orgCount = writer.batchInsert(orgsToInsert, "客户销售组织");
            int spInsertCount = writer.batchInsert(spsToInsert, "发货地址");
            int spUpdateCount = writer.batchUpdate(spsToUpdate, "发货地址");
            int spDeletedCount = writer.batchMarkDeleted(spIdsToMarkDeleted, "发货地址");
            logger.info("MYSE-13 子记录同步完成: 外部部门=" + deptCount
                    + ", salesOrg插入=" + orgCount
                    + ", shipTo新增=" + spInsertCount + ", shipTo更新=" + spUpdateCount
                    + ", shipTo标记删除=" + spDeletedCount);

            JSONObject data = new JSONObject();
            data.put("total", custArray.size());
            data.put("successCount", successes.size());
            data.put("failCount", failures.size());
            data.put("successes", successes);
            data.put("failures", failures);

            logger.info("MYSE-13 客户主数据接收成功: total=" + custArray.size()
                    + ", success=" + successes.size() + ", fail=" + failures.size());
            return HttpUtil.success(data).toJSONString();

        } catch (Exception e) {
            logger.error("MYSE-13 客户主数据处理异常", e);
            return HttpUtil.fail("INTERNAL_ERROR", e.getMessage()).toJSONString();
        }
    }
    /** 保留原接口类公开的辅助方法，委托报文映射组件。 */
    public Department buildFirstPushDepartment(Account account, String kunnr, Long accountId, Long busiType) {
        return mapper.buildFirstPushDepartment(account, kunnr, accountId, busiType);
    }
}
