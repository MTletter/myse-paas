package other.xsy.myse.apis.document;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.data.model.Delivery__c;
import com.rkhd.platform.sdk.data.model.Order__c;
import com.rkhd.platform.sdk.data.model.ProformaInvoice__c;
import com.rkhd.platform.sdk.data.model.Quote__c;
import com.rkhd.platform.sdk.http.RkhdBlob;
import com.rkhd.platform.sdk.http.RkhdHttpClient;
import com.rkhd.platform.sdk.http.RkhdHttpData;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.model.OperateResult;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.model.XObject;
import com.rkhd.platform.sdk.service.XObjectService;
import other.xsy.myse.utils.EntityTypes;
import other.xsy.myse.utils.HttpUtil;
import other.xsy.myse.utils.PdfDecoder;
import other.xsy.myse.utils.SapPackingPdfText;
import other.xsy.myse.utils.SapReferenceQuery;

import java.io.IOException;
import java.util.Collections;
import java.util.function.Supplier;

/**
 * MYSE-18 推送 PDF 文档
 * <p>
 * 接收 SAP 推送的 PDF 文档（报价单、订单、形式发票、交货单）。
 * 方向：SAP → mySE（被动接收）
 * </p>
 *
 * <p><b>销售易 API 路径</b>：/rest/data/v2.0/scripts/api/myse/document/pdf</p>
 *
 * <p><b>处理流程</b>：
 * <ol>
 *   <li>解析 base64 报文 → 业务单元(bu) / 单据类型(dt) / 单据号(dk) / 时间戳(ts) / PDF 字节</li>
 *   <li>PDF 上传文件服务拿 fileId</li>
 *   <li>按单据类型定位业务记录：<b>查不到则先创建一条只带编号的空单据，再把附件挂上去</b></li>
 * </ol>
 * 单据类型：Q=报价单 / P=订单 / I=形式发票 / D=交货单
 * </p>
 *
 * <p><b>日志规范</b>：入参（超长截断）+ 出参各一条，每次 XOQL 打完整 SQL，
 * 创建/挂载打关键 id，不打中间对象全量。</p>
 */
public class Myse18PdfPushService {

    private static final Logger logger = LoggerFactory.getLogger();

    private static final String TAG = "MYSE-18";

    /** 入参日志最大长度：PDF base64 很长，超出截断 */
    private static final int MAX_LOG_LEN = 1000;

    /** 各单据业务类型（entityType），取自租户元数据 busiTypeId */
    private static final Long ORDER_BUSI_TYPE;
    private static final Long QUOTE_BUSI_TYPE;
    private static final Long PROFORMA_INVOICE_BUSI_TYPE;
    private static final Long DELIVERY_BUSI_TYPE;

    static {
        EntityTypes types = new EntityTypes();
        ORDER_BUSI_TYPE = types.required("ORDER_BUSI_TYPE");
        QUOTE_BUSI_TYPE = types.required("QUOTE_BUSI_TYPE");
        PROFORMA_INVOICE_BUSI_TYPE = types.required("PROFORMA_INVOICE_BUSI_TYPE");
        DELIVERY_BUSI_TYPE = types.required("DELIVERY_BUSI_TYPE");
    }

    public String execute(String body) {
        String resp;
        try {
            logger.info(TAG + " 入参: " + (body != null && body.length() > MAX_LOG_LEN
                    ? body.substring(0, MAX_LOG_LEN) + "...(len=" + body.length() + ")" : body));
            resp = doPush(body);
        } catch (Exception e) {
            logger.error(TAG + " 处理异常: " + e.getMessage(), e);
            resp = HttpUtil.fail("INTERNAL_ERROR", e.getMessage()).toJSONString();
        }
        logger.info(TAG + " 出参: " + resp);
        return resp;
    }

    private String doPush(String body) throws Exception {
        if (body == null || body.isEmpty()) {
            return HttpUtil.fail("PARAM_EMPTY", "请求体不能为空").toJSONString();
        }
        JSONObject file = JSON.parseObject(body);

        PdfDecoder.ParsedInput data = PdfDecoder.decodeWithParams(file.getString("file"));
        String bu = data.getBusinessUnit();   // "MySECn"
        String dt = data.getDocumentType();   // "P"
        String dk = data.getDocumentKey();    // "2003598901"
        String ts = data.getTimestamp();      // "2012041:120000"
        byte[] pdf = data.getPdf();           // 真·PDF 字节
        if (dt.startsWith("D")) {
            byte[] repaired = SapPackingPdfText.repair(pdf);
            if (repaired != pdf) {
                logger.info(TAG + " 修复 SAP 装箱单中文字体编码 dk=" + dk);
                pdf = repaired;
            }
        }
        logger.info(TAG + " 解析结果: bu=" + bu + " dt=" + dt + " dk=" + dk
                + " ts=" + ts + " pdfSize=" + (pdf == null ? 0 : pdf.length));

        // 1. PDF 上传文件服务
        Long fileId = uploadPdf(dk, pdf);

        Target target = Target.resolve(dt);
        if (target == null) {
            logger.warn(TAG + " 未知单据类型，附件未挂载 dt=" + dt + " dk=" + dk + " fileId=" + fileId);
        } else {
            attach(target, dk, fileId);
        }
        return HttpUtil.success("PDF document push processed").toJSONString();
    }

    // PDF 上传

    private Long uploadPdf(String dk, byte[] pdf) throws IOException {
        RkhdBlob rkhdBlob = new RkhdBlob();
        rkhdBlob.setFileName(dk + ".pdf");
        rkhdBlob.setBytes(pdf);

        RkhdHttpData rkhdData = new RkhdHttpData();
        rkhdData.setCall_type("POST");
        rkhdData.setCallString("/rest/file/v2.0/file/batch");
        rkhdData.putFormData("files", rkhdBlob);
        rkhdData.putFormData("isImage", false);
        rkhdData.putFormData("needFileId", true);
        rkhdData.putHeader("Content-Type", "multipart/form-data");

        String response = RkhdHttpClient.instance().performRequest(rkhdData);
        JSONObject json = JSONObject.parseObject(response);
        Long fileId = json.getJSONArray("result").getJSONObject(0).getLong("fileId");
        logger.info(TAG + " 附件上传成功 fileId=" + fileId + " fileName=" + dk + ".pdf");
        return fileId;
    }

    /** 按 SAP 文档类型选择单据、编号字段和附件字段。 */
    private enum Target {
        QUOTE("报价单", Quote__c::new, QUOTE_BUSI_TYPE, "quoteNumberAutoGenerate__c", "quoteDocument__c"),
        ORDER("订单", Order__c::new, ORDER_BUSI_TYPE, "orderNumberAutoGenerate__c", "orderFile__c"),
        PREPAY("订单", Order__c::new, ORDER_BUSI_TYPE, "orderNumberAutoGenerate__c", "prePayFile__c"),
        INVOICE("形式发票", ProformaInvoice__c::new, PROFORMA_INVOICE_BUSI_TYPE, "name", "document__c"),
        DELIVERY("交货单", Delivery__c::new, DELIVERY_BUSI_TYPE, "name", "deliveryFile__c");

        final String label;
        final Supplier<XObject> factory;
        final Long entityType;
        final String numberField;
        final String fileField;

        Target(String label, Supplier<XObject> factory, Long entityType, String numberField, String fileField) {
            this.label = label;
            this.factory = factory;
            this.entityType = entityType;
            this.numberField = numberField;
            this.fileField = fileField;
        }

        static Target resolve(String type) {
            if (type.startsWith("Q")) {
                return QUOTE;
            }
            if (type.startsWith("P")) {
                return "P_ZBAP".equals(type) ? PREPAY : ORDER;
            }
            if (type.startsWith("I")) {
                return INVOICE;
            }
            return type.startsWith("D") ? DELIVERY : null;
        }
    }

    private void attach(Target target, String number, Long fileId) throws Exception {
        XObject update = target.factory.get();
        String sql = "select id from " + update.getApiKey() + " where " + target.numberField
                + "='" + SapReferenceQuery.escapeLiteral(number) + "'";
        logger.debug(TAG + " SQL: " + sql);
        XObjectService service = XObjectService.instance();
        Long id = firstId(service.query(sql, true));
        if (id == null) {
            logger.info(TAG + " " + target.label + "不存在，先创建 dk=" + number);
            XObject add = target.factory.get();
            add.setAttribute("entityType", target.entityType);
            add.setAttribute(target.numberField, number);
            if (target == Target.DELIVERY) {
                add.setAttribute("delivery__c", number);
            }
            OperateResult created = service.insert(add, true);
            id = created.getDataId();
            logger.info(TAG + " " + target.label + "创建结果 id=" + id + " dk=" + number
                    + " success=" + created.getSuccess() + " err=" + created.getErrorMessage());
        }
        if (id == null) {
            logger.error(TAG + " " + target.label + "定位失败，附件未挂载 dk=" + number + " fileId=" + fileId);
            return;
        }

        // 更新只提交 ID 和本次附件字段，不携带占位单据上的其他属性。
        update.setId(id);
        update.setAttribute(target.fileField, Collections.singletonList(Collections.singletonMap("id", fileId)));
        OperateResult result = service.update(update, true);
        String detail = target.label + " dk=" + number + " id=" + id + " field=" + target.fileField
                + " fileId=" + fileId + " 附件数=1";
        if (result == null || !Boolean.TRUE.equals(result.getSuccess())) {
            logger.error(TAG + " 附件挂载失败 " + detail + " err=" + (result == null ? "无结果" : result.getErrorMessage()));
        } else {
            logger.info(TAG + " 附件挂载完成 " + detail);
        }
    }

    /** 取 XOQL 结果首条记录的 id；无记录返回 null */
    private Long firstId(QueryResult<?> res) {
        if (res == null || res.getRecords() == null || res.getRecords().isEmpty()) {
            return null;
        }
        Object first = res.getRecords().get(0);
        return first instanceof XObject ? ((XObject) first).getId() : null;
    }
}
