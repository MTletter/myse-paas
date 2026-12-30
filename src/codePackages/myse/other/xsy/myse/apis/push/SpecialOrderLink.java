package other.xsy.myse.apis.push;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.SpecialOrderApplication__c;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.service.XObjectService;
import com.rkhd.platform.sdk.service.XoqlService;
import other.xsy.myse.utils.SapReferenceQuery;

/** 已落库的报价单或订单回写特价申请单，失败仅记录日志。 */
public enum SpecialOrderLink {
    QUOTATION("MYSE-14", "报价单", "quoteNumber", "relevantQuoteNumber__c"),
    ORDER("MYSE-15", "订单", "orderNumber", "relevantOrder__c");

    private static final Logger logger = LoggerFactory.getLogger();
    private final String tag;
    private final String label;
    private final String numberField;
    private final String relationField;

    SpecialOrderLink(String tag, String label, String numberField, String relationField) {
        this.tag = tag;
        this.label = label;
        this.numberField = numberField;
        this.relationField = relationField;
    }

    public void write(String pmsFlag, String pmsId, Long recordId, String number) {
        if (!"ESPA".equals(pmsFlag) || pmsId == null || pmsId.trim().isEmpty()) {
            return;
        }
        if (recordId == null) {
            logger.warn(tag + " 特价" + label + "未落库，跳过特价申请单回写 " + numberField + "=" + number
                    + ", pmsId=" + pmsId);
            return;
        }
        try {
            String sql = "SELECT id FROM specialOrderApplication__c WHERE specialOfferOrderNo__c = '"
                    + SapReferenceQuery.escapeLiteral(pmsId.trim()) + "' LIMIT 1";
            QueryResult<JSONObject> res = XoqlService.instance().query(sql);
            if (res == null || res.getRecords() == null || res.getRecords().isEmpty()) {
                logger.warn(tag + " 未找到特价申请单 specialOrderApplication__c: specialOfferOrderNo__c="
                        + pmsId + "（" + label + " " + numberField + "=" + number + " 不挂接）");
                return;
            }
            Long spId = res.getRecords().get(0).getLong("id");
            if (spId == null) {
                return;
            }
            SpecialOrderApplication__c sp = new SpecialOrderApplication__c();
            sp.setId(spId);
            if (this == QUOTATION) {
                sp.setRelevantQuoteNumber__c(recordId);
            } else {
                sp.setRelevantOrder__c(recordId);
            }
            OperateResult result = XObjectService.instance().update(sp, true);
            logger.info(tag + " 特价申请单回写" + label + ": spId=" + spId + ", " + relationField + "=" + recordId
                    + ", " + numberField + "=" + number
                    + ", success=" + (result != null && Boolean.TRUE.equals(result.getSuccess())));
        } catch (Exception e) {
            logger.error(tag + " 特价申请单回写异常 " + numberField + "=" + number + " pmsId=" + pmsId, e);
        }
    }
}
