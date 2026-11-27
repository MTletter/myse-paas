package other.xsy.myse.apis.customer;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.api.annotations.*;
import com.rkhd.platform.sdk.data.model.Account;
import com.rkhd.platform.sdk.data.model.AccountSalesOrg__c;
import com.rkhd.platform.sdk.data.model.Department;
import com.rkhd.platform.sdk.data.model.ShipToParty__c;

import static other.xsy.myse.utils.JsonValues.trimToNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import other.xsy.myse.apis.*;

/** 报文解析与实体构造；保持原接口处理顺序与异常规则。 */
final class CustomerMasterMapper extends CustomerMasterSupport {
    private final CustomerMasterService context;

    CustomerMasterMapper(CustomerMasterService context) {
        this.context = context;
    }

    Account buildAccount(JSONObject cust, Long existingId) {
        String kunnr = trimToNull(cust.getString("KUNNR"));
        if (kunnr == null || kunnr.isEmpty()) {
            throw new IllegalArgumentException("KUNNR 不能为空");
        }

        Account account = new Account();
        if (existingId != null) {
            account.setId(existingId);
        } else {
            // 标准对象 Account 创建时必须设置默认业务类型
            account.setEntityType(-11010000100001L);
        }

        // 客户名称：NAME1（中文名称，必填）
        String name1 = trimToNull(cust.getString("NAME1"));
        if (name1 == null || name1.isEmpty()) {
            throw new IllegalArgumentException("NAME1 客户名称不能为空");
        }
        account.setAccountName(name1);

        // 根级基础字段
        setAttr(account, "kunnr__c", kunnr);
        setAttr(account, "ktokd__c", cust.getString("KTOKD"));
        setAttr(account, "land1__c", cust.getString("LAND1"));
        setAttr(account, "lzone__c", cust.getString("LZONE"));
        setAttr(account, "spras__c", cust.getString("SPRAS"));

        // 名称3/名称4 拼接为完整英文名
        String name3 = trimToNull(cust.getString("NAME3"));
        String name4 = trimToNull(cust.getString("NAME4"));
        String fullName3 = (name3 == null ? "" : name3) + (name4 == null ? "" : name4);
        setAttr(account, "name3__c", fullName3.isEmpty() ? null : fullName3);
        setAttr(account, "stcd3__c", cust.getString("STCD3"));
        setAttr(account, "region__c", cust.getString("REGIO"));
        setAttr(account, "ort01__c", cust.getString("ORT01"));
        setAttr(account, "stras__c", cust.getString("STRAS"));
        setAttr(account, "patlz__c", cust.getString("PSTLZ"));
        setAttr(account, "sort1__c", cust.getString("SORT1"));
        setAttr(account, "zkunnr__c", cust.getString("ZKUNNR"));
        setAttr(account, "zname1__c", cust.getString("ZNAME1"));
        setAttr(account, "zstras__c", cust.getString("ZSTRAS"));
        setAttr(account, "stcd1__c", cust.getString("STCD1"));
        setAttr(account, "mailName__c", cust.getString("MAILNAME"));
        setAttr(account, "zipcode__c", cust.getString("ZIPCODE"));
        setAttr(account, "conper__c", cust.getString("CONPER"));

        // 映射图中存在、入参可能包含的其他根级字段
        setAttr(account, "aufsd__c", cust.getString("AUFSD"));
        setAttr(account, "faksd__c", cust.getString("FAKSD"));
        setAttr(account, "lifsd__c", cust.getString("LIFSD"));
        setAttr(account, "BRAN1__c", cust.getString("BRAN1"));
        setAttr(account, "businessId__c", cust.getString("BUSINESS_ID"));
        setAttr(account, "myseAdmin__c", cust.getString("MYSE_ADMIN"));
        setAttr(account, "mySeAdminPhone__c", cust.getString("MYSE_ADMIN_MOBILE"));
        setAttr(account, "newCode__c", cust.getString("NEWCODE"));
        setAttr(account, "uwaer__c", cust.getString("UWAER"));
        setAttr(account, "ykatr6__c", cust.getString("YKATR6"));
        setAttr(account, "ykatr7__c", cust.getString("YKATR7"));
        setAttr(account, "zflag__c", cust.getString("ZFLAG"));

        // 电话：TEL 为移动电话，TELF1/TEL_NUMBER 为首选电话号码
        setAttr(account, "tel__c", cust.getString("TEL"));
        String telF1 = firstNonEmpty(cust.getString("TELF1"), cust.getString("TEL_NUMBER"));
        setAttr(account, "telF1__c", telF1);
        setAttr(account, "fax", cust.getString("FAX_NUMBER"));

        // 银行：根级不存在时取 Bank 嵌套对象（Bank 可能是对象或数组）
        String bankA = firstNonEmpty(getStr(cust, "BANKA"), nestedBankValue(cust, "B_BANKA"));
        String bankN = firstNonEmpty(getStr(cust, "BANKN"), nestedBankValue(cust, "B_BANKN"));
        setAttr(account, "bankA__c", bankA);
        setAttr(account, "bankN__c", bankN);

        setAttr(account,"cassd__c",cust.getString("CASSD"));
        setAttr(account,"loevm__c", cust.getString("LOEVM"));

        return account;
    }

    public Department buildFirstPushDepartment(Account account, String kunnr, Long accountId,Long busiType) {
        Department dept = new Department();
        dept.setEntityType(busiType);
        dept.setDepartName(account.getAccountName());
        dept.setDepartCode(kunnr);
        dept.setParentDepartId(ParentDepartId);
        dept.setSpecialType(1);
        dept.setDepartType(2);
        dept.setActiveFlg(Boolean.TRUE);
        dept.setAttribute("relationAccount", accountId);
        return dept;
    }

    List<AccountSalesOrg__c> buildSalesOrgs(Long accountId, JSONObject cust) {
        List<AccountSalesOrg__c> list = new ArrayList<>();
        JSONArray salesArea = cust.getJSONArray("SalesArea");
        if (salesArea == null || salesArea.isEmpty()) {
            return list;
        }
        Long busiType = resolveBusinessType("accountSalesOrg__c");
        for (int i = 0; i < salesArea.size(); i++) {
            JSONObject item = salesArea.getJSONObject(i);
            if (item == null) {
                continue;
            }
            AccountSalesOrg__c org = new AccountSalesOrg__c();
            org.setPurchaseId__c(accountId);                 // 关联回客户主记录
            if (busiType != null) {
                org.setEntityType(busiType);
            }

            // 销售组织（S_VKORG，如 N001）→ salesOrg__c（Long lookup，反查 Saleorg__c.id）
            String vkorg = trimToNull(item.getString("S_VKORG"));
            if (vkorg != null) {
                org.setName(cust.get("KUNNR") + "-" + vkorg);
                Long salesOrgId = resolveSaleOrg(vkorg);
                if (salesOrgId != null) {
                    org.setSalesOrg__c(salesOrgId);
                } else {
                    logger.warn("MYSE-13 未找到销售组织 Saleorg__c: code=" + vkorg);
                }
            } else {
                org.setName(cust.get("KUNNR") + "-salesorg" + i);
            }

            // 分销渠道（S_VTWEG）→ disChannel__c（Integer）
            Integer vtweg = parseInteger(item.getString("S_VTWEG"));
            if (vtweg != null) {
                org.setDisChannel__c(vtweg);
            }

            // 其余销售组织维度字段（SAP S_* → CRM s_*）
            setAttr(org, "s_Spart__c", item.getString("S_SPART"));
            setAttr(org, "s_Bzirk__c", item.getString("S_BZIRK"));
            setAttr(org, "s_Vkbur__c", item.getString("S_VKBUR"));
            setAttr(org, "s_Vkgrp__c", item.getString("S_VKGRP"));
            setAttr(org, "s_Kdgrp__c", item.getString("S_KDGRP"));
            setAttr(org, "s_Waers__c", item.getString("S_WAERS"));
            setAttr(org, "s_Zterm__c", item.getString("S_ZTERM"));
            setAttr(org, "s_Kalks__c", item.getString("S_KALKS"));
            setAttr(org, "s_Pltyp__c", item.getString("S_PLTYP"));
            setAttr(org, "s_Lprio__c", item.getString("S_LPRIO"));
            setAttr(org, "s_Vsbed__c", item.getString("S_VSBED"));
            setAttr(org, "s_Vwerk__c", item.getString("S_VWERK"));
            setAttr(org, "s_Antlf__c", item.getString("S_ANTLF"));
            setAttr(org, "s_Untto__c", item.getString("S_UNTTO"));
            setAttr(org, "s_Uebto__c", item.getString("S_UEBTO"));
            setAttr(org, "s_Inco1__c", item.getString("S_INCO1"));
            setAttr(org, "s_Kkber__c", item.getString("S_KKBER"));
            setAttr(org, "s_Kabss__c", item.getString("S_KABSS"));
            setAttr(org, "s_Ktgrd__c", item.getString("S_KTGRD"));
            setAttr(org, "s_Awahr__c", item.getString("S_AWAHR"));
            setAttr(org, "s_Kzazu__c", item.getString("S_KZAZU"));
            setAttr(org, "s_Taxkd__c", item.getString("S_TAXKD"));
            setAttr(org, "s_Aufsd__c", item.getString("S_AUFSD"));
            setAttr(org, "s_Faksd__c", item.getString("S_FAKSD"));
            setAttr(org, "s_Lifsd__c", item.getString("S_LIFSD"));
            setAttr(org, "s_Cassd__c", item.getString("S_CASSD"));
            setAttr(org, "s_Kztlf__c", item.getString("S_KZTLF"));
            setAttr(org, "s_Zflag__c", item.getString("S_ZFLAG"));
            setAttr(org, "s_Loevm__c", item.getString("S_LOEVM"));

            list.add(org);
        }
        return list;
    }

    List<ShipToParty__c> buildShipToParties(Long accountId, JSONObject cust,
                                                    Map<String, Long> accountIdByKunnr,
                                                    Map<String, List<Long>> existingSpByKey,
                                                    Set<String> matchedSpKeys,
                                                    List<Long> spIdsToMarkDeleted) {
        List<ShipToParty__c> list = new ArrayList<>();
        JSONArray pf = cust.getJSONArray("Partny_function");
        if (pf == null || pf.isEmpty()) {
            return list;
        }
        Long busiType = resolveBusinessType("shipToParty__c");
        int skipped = 0;
        int noKeySkipped = 0;
        int dupSkipped = 0;
        // 同一 (账户 + F_KUNNR) 在本次报文内去重：后到的覆盖先到的，保证唯一键只产出一条
        Map<String, ShipToParty__c> byKey = new LinkedHashMap<>();
        for (int i = 0; i < pf.size(); i++) {
            JSONObject item = pf.getJSONObject(i);
            if (item == null) {
                continue;
            }
            String parvw = getStr(item, "PARVW", "F_PARVW", "parvw");
            // 只保留 SH（发货方）：WE 及其余功能全部跳过
            if (parvw == null || !"SH".equalsIgnoreCase(parvw.trim())) {
                skipped++;
                continue;
            }
            // 唯一标识 F_KUNNR：缺失则无法参与匹配更新，跳过（否则每次推送都会新增重复记录）
            String kunn2 = getStr(item, "KUNN2", "F_KUNNR", "kunn2");
            if (kunn2 == null || kunn2.trim().isEmpty()) {
                noKeySkipped++;
                continue;
            }
            String spKey = accountId + "#" + kunn2.trim();

            ShipToParty__c sp = new ShipToParty__c();
            sp.setPurchaseId__c(accountId);                 // 关联回客户主记录
            if (busiType != null) {
                sp.setEntityType(busiType);
            }

            // 唯一标识：SAP F_KUNNR → kunnr__c（发货地址代码文本）
            sp.setKunnr__c(kunn2.trim());

            // 功能标识（PARVW，如 WE/SH）
            sp.setF_Parvw__c(parvw.trim());

            // 销售组织（VKORG）→ f_Vkorg__c（Long lookup，反查 Saleorg__c.id）
            String vkorg = getStr(item, "VKORG", "F_VKORG", "vkorg");
            if (vkorg != null) {
                Long salesOrgId = resolveSaleOrg(vkorg);
                if (salesOrgId != null) {
                    sp.setF_Vkorg__c(salesOrgId);
                } else {
                    logger.warn("MYSE-13 未找到合作伙伴销售组织 Saleorg__c: code=" + vkorg);
                }
            }

            // 分销渠道（VTWEG）→ f_Vtweg__c（Integer）
            Integer vtweg = parseInteger(getStr(item, "VTWEG", "F_VTWEG", "vtweg"));
            if (vtweg != null) {
                sp.setF_Vtweg__c(vtweg);
            }

            // 产品组（SPART）→ f_Spart__c（String）
            String spart = getStr(item, "SPART", "F_SPART", "spart");
            if (spart != null) {
                sp.setF_Spart__c(spart);
            }

            // 发货地址文本（shipToAddress__c）：按设计该字段为地址代码(customId__c)派生的展示值，
            // 不接受自由文本（写入后平台仍显示默认占位）。本接口暂留空，地址后续由人工维护或
            // 通过 customId__c（地址代码 lookup）补全。故此处不设置 shipToAddress__c。

            // 名称：客户号 - 功能码 - 合作伙伴客户号（F_KUNNR 已保证非空）
            StringBuilder nm = new StringBuilder();
            nm.append(cust.get("KUNNR")).append("-").append(parvw.trim()).append("-").append(kunn2.trim());
            Long customId = accountIdByKunnr.get(kunn2.trim());
            if (customId != null) {
                sp.setCustomId__c(customId);   // 送达方（lookup account）
            }
            sp.setName(nm.toString());

            // 匹配已有记录：命中 → 回填 id 走更新；同一键下多余的（历史重复）→ 标记删除
            List<Long> oldIds = existingSpByKey == null ? null : existingSpByKey.get(spKey);
            if (oldIds != null && !oldIds.isEmpty()) {
                sp.setId(oldIds.get(0));
                if (oldIds.size() > 1) {
                    spIdsToMarkDeleted.addAll(oldIds.subList(1, oldIds.size()));
                }
            }
            // 正常记录显式置为未删除（可复活此前被标记删除的）
            sp.setAttribute("isDeleted__c", 2);
            matchedSpKeys.add(spKey);
            if (byKey.containsKey(spKey)) {
                dupSkipped++;   // 同一 F_KUNNR 的 SAP 重复行，后到的覆盖先到的
            }
            byKey.put(spKey, sp);
        }
        list.addAll(byKey.values());
        if (skipped > 0) {
            logger.info("MYSE-13 KUNNR=" + cust.get("KUNNR") + " 跳过非 SH 合作伙伴功能 " + skipped
                    + " 条（只落发货方 SH）");
        }
        if (dupSkipped > 0) {
            logger.info("MYSE-13 KUNNR=" + cust.get("KUNNR") + " F_KUNNR 重复行去重 " + dupSkipped + " 条");
        }
        if (noKeySkipped > 0) {
            logger.warn("MYSE-13 KUNNR=" + cust.get("KUNNR") + " 跳过缺少 KUNN2/F_KUNNR 的合作伙伴功能 "
                    + noKeySkipped + " 条（无唯一标识，无法匹配更新）");
        }
        return list;
    }
}
