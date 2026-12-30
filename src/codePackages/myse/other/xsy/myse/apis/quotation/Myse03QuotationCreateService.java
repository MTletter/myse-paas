package other.xsy.myse.apis.quotation;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.MessageCenter__c;
import com.rkhd.platform.sdk.data.model.Quote__c;
import com.rkhd.platform.sdk.exception.CustomConfigException;
import com.rkhd.platform.sdk.http.CommonData;
import com.rkhd.platform.sdk.http.CommonHttpClient;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.service.CustomConfigService;
import com.rkhd.platform.sdk.service.XObjectService;
import com.rkhd.platform.sdk.service.XoqlService;
import org.apache.commons.lang.StringUtils;
import other.xsy.myse.apis.QuotationApiBase;
import other.xsy.myse.utils.ApiLog;
import other.xsy.myse.utils.HttpUtil;
import other.xsy.myse.utils.PiConfig;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static other.xsy.myse.utils.JsonValues.formatDateSAP;
import static other.xsy.myse.utils.StringUtil.padKunnr;

/**
 * MYSE-03 报价单创建
 * <p>
 * 调用 SAP BAPI：Z_BAPI_QUOTATION_ENTRY
 * 方向：mySE → PI → SAP
 * </p>
 *
 * <p><b>销售易 API 路径</b>：/rest/data/v2.0/scripts/api/myse/quotation/create</p>
 *
 * <p><b>业务说明</b>：正式创建报价单并落库 SAP。</p>
 *
 * <p><b>入参</b>：{"id": 报价单id}</p>
 *
 * <p><b>选型配置 XML 来源优先级（2026-10-17，与 MYSE-02 保持一致）</b>：
 * <ol>
 *   <li>{@code selectionXml__c} 有值 → <b>直接用前端传的 XML，不调 hive 接口</b>；</li>
 *   <li>否则 {@code selectionId__c} 有值 → 按该配置ID 调 hive 接口取 XML（同一请求内按 id 缓存）；</li>
 *   <li>两者都无 → 该行不产生配置数据。</li>
 * </ol>
 * </p>
 *
 * <p>辅助查询 / VKORG 解析 / 选型配置块 / 报文构建见 {@link QuotationApiBase}（与 MYSE-02 共用）。</p>
 */
public class Myse03QuotationCreateService extends QuotationApiBase {

    private PiConfig.Entry schneider;
    private Long messageCenterType;

    @Override
    protected String tag() {
        return "MYSE-03";
    }

    private void loadNotificationType() {
        try {
            Map<String, String> config = CustomConfigService.instance().getConfigSet("entityType");
            messageCenterType = Long.parseLong(config.get("MessageCenter"));
        } catch (CustomConfigException e) {
            throw new RuntimeException(e);
        }
    }

    public String execute(String body) {
        Long quoteId = null;
        try {
            if (body == null || body.isEmpty()) {
                return HttpUtil.fail("PARAM_EMPTY", "请求体不能为空").toJSONString();
            }

            JSONObject requestBody = JSON.parseObject(body);
            logger.info("MYSE-03 请求: " + ApiLog.summary(requestBody));
            logger.debug("MYSE-03 请求: " + requestBody.toJSONString());

            PiConfig.Entry pi = PiConfig.get("MYSE-03");
            schneider = PiConfig.get("MYSE-SCHNEIDER");
            loadNotificationType();

            quoteId = requestBody.getLong("id");
            if (quoteId == null) {
                return HttpUtil.fail("PARAM_ERROR", "id 不能为空").toJSONString();
            }

            // 查报价单主记录
            Quote__c quote = new Quote__c();
            quote.setId(quoteId);
            quote = XObjectService.instance().get(quote, true);

            logger.info("MYSE-03 加载报价单 quoteId=" + quoteId);

            // 查明细（用 XOQL 取 JSONObject，确保拿到 model.jar 可能缺少 getter 的字段如 configurationID__c / shipToAddress__c）
            String detailSql = "SELECT id, posicion__c, catalogNumber__c, quantity__c, requestedDeliveryDate__c, "
                    + "shipToAddress__c, configurationID__c, selectionId__c, selectionXml__c, shipTo__c.kunnr__c kunnr "
                    + "FROM quoteDetail__c WHERE quoteId__c=" + quoteId;
            logger.info("MYSE-03 明细SQL: " + detailSql);
            QueryResult<JSONObject> detailRes = XoqlService.instance().query(detailSql);
            List<JSONObject> details = detailRes.getRecords() != null ? detailRes.getRecords() : Collections.emptyList();
            logger.info("MYSE-03 明细数: " + details.size());

            // 批量反查产品名称（catalogNumber__c → product.productName）
            Map<Long, String> productNameMap = queryProductNames(details);

            // 查产品销售组织 → 销售组织编码，命中 WG01/IB01 才回传 VKORG（其余留空）
            String vkorg = resolveVkorg(details);

            // 查客户代码（purchaserId__c → account.kunnr__c），不足10位前补0（SAP CHAR10）
            String kunnr = padKunnr(queryKunnr(quote.getPurchaserId__c()));

            // 送达方客户代码（表头 CUSTOMERID）：quote__c.shipTo__c → shipToParty__c.kunnr__c
            String shipToKunnr = queryShipToKunnr(quote.getShipTo__c());

            // 构建 SAP 报文并调用 PI
            JSONObject sapPayload = buildPayload(quote.getQuoteNumberAutoGenerate__c(),
                    formatDateSAP(quote.getCreatedAt()), quote.getPurchaseOrder__c(),
                    details, productNameMap, "CN", kunnr, shipToKunnr, vkorg);
            logger.info("MYSE-03 SAP报文: " + ApiLog.summary(sapPayload));
            logger.debug("MYSE-03 SAP报文: " + sapPayload.toJSONString());

            JSONObject piResponse = HttpUtil.post(pi, sapPayload);

            if (piResponse == null) {
                String message = "SAP 返回为空(出站异常)";
                logger.error("MYSE-03 " + message);
                updateSyncStatus(quoteId, 3, message);
                return HttpUtil.fail("OUTBOUND_ERROR", message).toJSONString();
            }

            JSONObject response = piResponse.getJSONObject("RESP_QUOTATION");
            if ("E".equals(response.getString("RETURNCODE"))) {
                String message = response.getString("RETURNMESSAGE");
                logger.error("MYSE-03 调用失败: " + piResponse.toJSONString());
                updateSyncStatus(quoteId, 3, message);
                return HttpUtil.fail("PI_ERROR", message).toJSONString();
            }

            String quoteNumber = response.getString("VBELN");
            logger.info("MYSE-03 成功 quoteId=" + quoteId + " VBELN=" + quoteNumber);
            updateSyncStatus(quoteId, 2, quoteNumber);
            return piResponse.toJSONString();

        } catch (Exception e) {
            logger.error("MYSE-03 执行异常", e);
            updateSyncStatus(quoteId, 3, e.getMessage());
            return HttpUtil.fail("INTERNAL_ERROR", e.getMessage()).toJSONString();
        }
    }

    /**
     * 调用 Schneider 选型配置器 hive 接口，返回 XML 字符串。失败时返回 null。
     * URL/Token 取自 SystemConfig MYSE-SCHNEIDER；配置缺失则跳过配置块。
     */
    @Override
    protected String fetchSchneiderXml(String configId) {
        if (schneider == null || StringUtils.isBlank(schneider.getUrl())) {
            logger.warn("MYSE-03 Schneider 配置缺失(SystemConfig MYSE-SCHNEIDER)，跳过配置块");
            return null;
        }
        String url = schneider.getUrl() + configId + "/hive";
        try {
            CommonData cd = new CommonData(url, "GET", "");
            cd.putHeader("Authorization", "Bearer " + (schneider.getToken() == null ? "" : schneider.getToken()));
            cd.putHeader("Accept", "application/xml");
            CommonHttpClient client = new CommonHttpClient();
            String xml = client.performRequest(cd);
            if (StringUtils.isBlank(xml)) {
                logger.warn("MYSE-03 Schneider 返回空, configId=" + configId);
                return null;
            }
            return xml;
        } catch (Exception e) {
            logger.error("MYSE-03 Schneider 调用异常, configId=" + configId, e);
            return null;
        }
    }

    /**
     * 回写报价单同步状态：syncStatus__c（2=成功，3=失败）、syncDescription__c（接口返回信息/异常信息）。
     * 内部 try-catch，回写失败不影响主流程返回。
     */
    private void updateSyncStatus(Long quoteId, int status, String description) {
        if (quoteId == null) {
            return;
        }
        try {
            Quote__c original = new Quote__c();
            original.setId(quoteId);
            original = XObjectService.instance().get(original, true);

            Quote__c update = new Quote__c();
            update.setId(quoteId);
            update.setSyncStatus__c(status);
            update.setSyncDescription__c(description == null ? "" : description);
            if (status == 2) {
                update.setQuoteNumberAutoGenerate__c(description);
                update.setQuoteStatus__c(2);
                sendConfirmationTodo(original);
            } else {
                update.setQuoteStatus__c(7);
            }
            update.setStatusDate__c(System.currentTimeMillis());
            OperateResult result = XObjectService.instance().update(update);
            logger.info("MYSE-03 同步状态回写 quoteId=" + quoteId + " status=" + status
                    + " success=" + result.getSuccess() + " err=" + result.getErrorMessage());
        } catch (Exception e) {
            logger.error("MYSE-03 更新同步状态失败 quoteId=" + quoteId, e);
        }
    }

    /** 待确认任务使用回写前的报价单号。 */
    private void sendConfirmationTodo(Quote__c quote) throws Exception {
        String number = quote.getQuoteNumberAutoGenerate__c();
        String title = "【待确认】报价单:" + number + " 待确认";
        MessageCenter__c todo = new MessageCenter__c();
        todo.setEntityType(messageCenterType);
        todo.setName(title);
        todo.setContent__c(title + ",请尽快处理。");
        todo.setAccount__c(quote.getPurchaserId__c());
        todo.setOwnerId(quote.getOwnerId());
        todo.setPublishTime__c(System.currentTimeMillis());
        todo.setMessageType__c(1);
        todo.setTodoType__c(2);
        todo.setDataId__c(number);
        todo.setObjectKey__c("quote__c");
        logger.info("MYSE-03 待确认通知 name=" + title + " accountId=" + quote.getPurchaserId__c()
                + " ownerId=" + quote.getOwnerId());
        OperateResult result = XObjectService.instance().insert(todo, true);
        logger.info("MYSE-03 待确认通知写入 quoteNumber=" + number + " result=" + result);
    }
}
