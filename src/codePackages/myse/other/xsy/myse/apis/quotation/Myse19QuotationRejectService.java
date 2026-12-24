package other.xsy.myse.apis.quotation;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.api.annotations.RestBeanParam;
import com.rkhd.platform.sdk.data.model.MessageCenter__c;
import com.rkhd.platform.sdk.data.model.Quote__c;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.service.CustomConfigService;
import com.rkhd.platform.sdk.service.XObjectService;
import other.xsy.myse.apis.SapPushBaseApi;
import other.xsy.myse.utils.HttpUtil;
import other.xsy.myse.utils.PiConfig;
import other.xsy.myse.utils.QueryUtil;

import java.util.Map;

/**
 * MYSE-19 报价单拒单
 * <p>
 * mySE 通知 SAP ERP 拒绝指定报价单。
 * 方向：mySE → PI → SAP
 * </p>
 *
 * <p><b>销售易 API 路径</b>：/rest/data/v2.0/scripts/api/myse/quotation/reject</p>
 *
 * <p><b>业务说明</b>：前端传报价单对象 id + 拒绝原因，后端按 id 查 Quote__c，
 * 取 quoteNumberAutoGenerate__c 填入 SAP 入参 IV_VBELN，
 * 拒绝原因 refusalReason__c（选项序号）经选项集反查 <b>apiKey（Y1~Y4）</b>填入 IV_ABGRU，
 * 同步成功后回写报价单状态 quoteStatus__c = 5（拒单），并发送站内通知。</p>
 */
public class Myse19QuotationRejectService extends SapPushBaseApi {

    private static final String TAG = "MYSE-19";
    private static final Integer QUOTE_STATUS_REJECTED = 5;

    private static  String PI_URL ;

    private static  String API_TOKEN;

    @Override
    protected String tag() {
        return TAG;
    }

    @Override
    protected Long messageCenterBusiType() {
        try {
            Map<String, String> config = CustomConfigService.instance().getConfigSet("entityType");
            String value = config == null ? null : trimToNull(config.get("MessageCenter"));
            return value == null ? null : Long.valueOf(value);
        } catch (Exception e) {
            logger.error(TAG + " 读取消息中心业务类型失败", e);
            return null;
        }
    }

    /** 延迟加载 PI 配置（不在 static 块里做 SDK 查询，避免类初始化阶段类加载失败）。 */
    private static void ensureConfigLoaded() {
        if (PI_URL == null) {
            PiConfig.Entry c = PiConfig.get("MYSE-19");
            if (c != null) {
                PI_URL = c.getUrl();
                API_TOKEN = c.getToken();
            }
        }
    }

    public String execute(@RestBeanParam(name="json") String body) {
        try {
            if (body == null || body.isEmpty()) {
                return HttpUtil.fail("PARAM_EMPTY", "请求体不能为空").toJSONString();
            }

            JSONObject requestBody = JSON.parseObject(body);

            // ===== 1) 前端仅传报价单对象 id =====
            Long quoteId = requestBody.getLong("id");
            Integer refusalReason = requestBody.getInteger("refusalReason__c");
            if (quoteId == null) {
                return HttpUtil.fail("PARAM_ERROR", "报价单id(id)不能为空").toJSONString();
            }
            logger.info("MYSE-19 报价单拒单请求 quoteId=" + quoteId);
            ensureConfigLoaded();

            // ===== 2) 按 id 查报价单，取 SAP 单号 quoteNumberAutoGenerate__c =====
            Quote__c quote = new Quote__c();
            quote.setId(quoteId);
            quote = XObjectService.instance().get(quote, true);
            String vbeln = quote == null ? null : quote.getQuoteNumberAutoGenerate__c();
            if (vbeln == null || vbeln.trim().isEmpty()) {
                return HttpUtil.fail("PARAM_ERROR", "报价单未生成编号 quoteNumberAutoGenerate__c，无法拒单").toJSONString();
            }

            // ===== 3) 组装 SAP 入参（IV_ABGRU 传拒绝原因选项的 apiKey） =====
            String abgru = resolveRefusalApiKey(refusalReason);
            JSONObject sapPayload = new JSONObject();
            sapPayload.put("IV_ABGRU", abgru);
            sapPayload.put("IV_POSNR", "");
            sapPayload.put("IV_VBELN", vbeln);
            JSONObject ret = new JSONObject();
            ret.put("item", new JSONObject());
            sapPayload.put("RETURN", ret);
            logger.info("MYSE-19 SAP报文: " + other.xsy.myse.utils.ApiLog.summary(sapPayload));
            logger.debug("MYSE-19 SAP报文: " + sapPayload.toJSONString());

            // ===== 4) 出站调用 SAP PI =====
            JSONObject piResponse = HttpUtil.post(PI_URL, sapPayload, API_TOKEN);
            logger.info("MYSE-19 piResponse: " + other.xsy.myse.utils.ApiLog.summary(piResponse));
            logger.debug("MYSE-19 piResponse: " + piResponse);

            // ===== 5) 调用失败（含网关/出站异常）不更新状态 =====
            if (piResponse == null || piResponse.containsKey("error")) {
                String errMsg = piResponse == null ? "SAP PI 返回为空" : piResponse.getString("error");
                JSONObject result = piResponse == null ? null : piResponse.getJSONObject("RETURN");
                JSONObject item = result == null ? null : result.getJSONObject("item");
                String detail = item == null ? null : trimToNull(item.getString("MSG"));
                if (detail != null) {
                    errMsg += "," + detail;
                }
                logger.error("MYSE-19 SAP PI 调用失败: " + errMsg);
                return HttpUtil.fail("OUTBOUND_ERROR", "SAP PI 调用失败: " + errMsg).toJSONString();
            }

            // ===== 5.5) SAP 业务失败（RETURNCODE=E）不更新状态 =====
            String returnCode = piResponse.getString("RETURNCODE");
            if ("E".equalsIgnoreCase(returnCode)) {
                String errMsg = piResponse.getString("RETURNMESSAGE");
                logger.error("MYSE-19 SAP返回失败: " + piResponse.toJSONString());
                return HttpUtil.fail("PI_ERROR",
                        (errMsg == null || errMsg.isEmpty()) ? "SAP 拒单失败" : errMsg).toJSONString();
            }

            // 状态回写成功后关闭待确认事项，首次变为拒单时发送通知。
            if (updateQuoteStatus(quoteId, refusalReason)) {
                closeConfirmationTodo(vbeln);
                if (!QUOTE_STATUS_REJECTED.equals(quote.getQuoteStatus__c())) {
                    sendRejectionNotification(quote, vbeln);
                }
            }

            return HttpUtil.success(piResponse).toJSONString();

        } catch (Exception e) {
            logger.error("MYSE-19 报价单拒单异常", e);
            return HttpUtil.fail("INTERNAL_ERROR", e.getMessage()).toJSONString();
        }
    }

    /**
     * 解析拒绝原因选项的 <b>apiKey</b>，作为 SAP 入参 IV_ABGRU 下发。
     *
     * <p>quote__c.refusalReason__c 是 picklist，值为选项序号（1~4），SAP 侧要的是业务编码
     * （apiKey，Y1~Y4），所以不能直接传序号：</p>
     * <pre>
     * value=1「需求变动」→ apiKey=Y1
     * value=2「重复下单」→ apiKey=Y2
     * value=3「物料/数量/折扣错误」→ apiKey=Y3
     * value=4「施耐德原因」→ apiKey=Y4
     * </pre>
     *
     * @param reason 前端传的 refusalReason__c（选项序号）
     * @return 对应 apiKey；未命中返回空串（由 SAP 侧校验拦截）
     */
    private String resolveRefusalApiKey(Integer reason) {
        if (reason == null) {
            logger.warn("MYSE-19 拒绝原因 refusalReason__c 为空，IV_ABGRU 下发空串");
            return "";
        }
        try {
            Map<String, Map<String, Integer>> picklistMap =
                    QueryUtil.getPicklistDescriptionApiKeyToValue("quote__c");
            Map<String, Integer> opts = picklistMap == null ? null : picklistMap.get("refusalReason__c");
            if (opts == null || opts.isEmpty()) {
                logger.error("MYSE-19 未取到 quote__c.refusalReason__c 选项集，IV_ABGRU 下发空串");
                return "";
            }
            for (Map.Entry<String, Integer> e : opts.entrySet()) {
                if (reason.equals(e.getValue())) {
                    logger.info("MYSE-19 拒绝原因映射: value=" + reason + " → IV_ABGRU=" + e.getKey());
                    return e.getKey();
                }
            }
            // 选项集里没有该值（数据脏或选项调整过）：原样下发序号值，不静默吞掉
            logger.warn("MYSE-19 拒绝原因 value=" + reason
                    + " 不在 quote__c.refusalReason__c 选项集内，IV_ABGRU 原样下发该值。可选 apiKey="
                    + opts.keySet());
            return String.valueOf(reason);
        } catch (Exception e) {
            logger.error("MYSE-19 解析拒绝原因 apiKey 失败 value=" + reason, e);
            return "";
        }
    }

    /** 回写报价单状态，返回 CRM 是否实际保存成功。 */
    private boolean updateQuoteStatus(Long quoteId, Integer refusalReason) {
        try {
            Quote__c q = new Quote__c();
            q.setId(quoteId);
            q.setQuoteStatus__c(QUOTE_STATUS_REJECTED);
            q.setStatusDate__c(System.currentTimeMillis());
            q.setRefusalReason__c(refusalReason);
            OperateResult result = XObjectService.instance().update(q);
            if (result == null || !Boolean.TRUE.equals(result.getSuccess())) {
                logger.error(TAG + " 回写报价单拒单状态失败 quoteId=" + quoteId
                        + " err=" + (result == null ? "返回为空" : result.getErrorMessage()));
                return false;
            }
            logger.info(TAG + " 报价单拒单状态已回写 quoteId=" + quoteId);
            return true;
        } catch (Exception e) {
            logger.error(TAG + " 回写报价单拒单状态异常 quoteId=" + quoteId, e);
            return false;
        }
    }

    private void closeConfirmationTodo(String quoteNumber) {
        try {
            String sql = "SELECT id FROM messageCenter__c WHERE isHandle__c = 2 AND todoType__c = 2"
                    + " AND messageType__c = 1 AND dataId__c = '" + escape(quoteNumber) + "'";
            logger.info(TAG + " 查询待确认待办 SQL: " + sql);
            XObjectService service = XObjectService.instance();
            QueryResult<MessageCenter__c> result = service.query(sql, true);
            if (result == null || result.getRecords() == null || result.getRecords().isEmpty()) {
                return;
            }
            MessageCenter__c todo = result.getRecords().get(0);
            todo.setIsHandle__c(1);
            OperateResult updated = service.update(todo, true);
            logger.info(TAG + " 待确认待办处理 quoteNumber=" + quoteNumber + " messageId=" + todo.getId()
                    + " success=" + (updated != null && Boolean.TRUE.equals(updated.getSuccess())));
        } catch (Exception e) {
            logger.error(TAG + " 关闭待确认待办失败 quoteNumber=" + quoteNumber, e);
        }
    }

    private void sendRejectionNotification(Quote__c quote, String quoteNumber) {
        Long ownerId = quote.getOwnerId();
        Long accountId = quote.getPurchaserId__c();
        if (ownerId == null || ownerId <= 0 || accountId == null || accountId <= 0) {
            logger.warn(TAG + " 报价单账户或负责人缺失，跳过拒单通知 quoteId=" + quote.getId()
                    + " accountId=" + accountId + " ownerId=" + ownerId);
            return;
        }
        try {
            MessageCenter__c message = newNotification("【通知】报价单已拒单",
                    "报价单 " + quoteNumber + " 已拒单。", accountId, ownerId, quoteNumber, "quote__c",
                    QuotationPushSupport.MSG_STATUS_CHANGED);
            if (message.getEntityType() == null) {
                logger.warn(TAG + " 未配置消息中心业务类型，跳过拒单通知 quoteId=" + quote.getId());
                return;
            }
            OperateResult result = XObjectService.instance().insert(message, true);
            if (result == null || !Boolean.TRUE.equals(result.getSuccess())) {
                logger.error(TAG + " 拒单通知写入失败 quoteId=" + quote.getId() + " ownerId=" + ownerId
                        + " err=" + (result == null ? "返回为空" : result.getErrorMessage()));
                return;
            }
            logger.info(TAG + " 拒单通知已发送 quoteId=" + quote.getId() + " ownerId=" + ownerId
                    + " messageId=" + result.getDataId());
        } catch (Exception e) {
            logger.error(TAG + " 写入拒单通知异常 quoteId=" + quote.getId(), e);
        }
    }
}
