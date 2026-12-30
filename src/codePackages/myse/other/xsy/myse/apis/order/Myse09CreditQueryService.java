package other.xsy.myse.apis.order;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import other.xsy.myse.utils.ApiLog;
import other.xsy.myse.utils.HttpUtil;
import other.xsy.myse.utils.PiConfig;

/**
 * MYSE-09 信用额度查询
 * <p>
 * 调用 SAP BAPI：Z_RFC_CALL_CREDIT_LIMITE_NEW
 * 方向：mySE → PI → SAP
 * </p>
 *
 * <p><b>销售易 API 路径</b>：/rest/data/v2.0/scripts/api/myse/credit/query</p>
 *
 * <p><b>业务说明</b>：查询客户信用额度及使用情况。</p>
 */
public class Myse09CreditQueryService {

    private static final Logger logger = LoggerFactory.getLogger();

    public String execute(String body) {
        try {
            if (body == null || body.isEmpty()) {
                return HttpUtil.fail("PARAM_EMPTY", "请求体不能为空").toJSONString();
            }

            JSONObject requestBody = JSON.parseObject(body);
            logger.info("MYSE-09 请求: " + ApiLog.summary(requestBody));
            logger.debug("MYSE-09 请求: " + requestBody.toJSONString());
            PiConfig.Entry pi = PiConfig.get("MYSE-09");

            JSONObject piResponse = HttpUtil.post(pi, requestBody);

            if (piResponse.containsKey("MESSAGE") && !piResponse.getJSONObject("MESSAGE").getString("RETURNCODE").equals("S")) {
                logger.error("MYSE-09 SAP PI 调用失败: " + piResponse.toJSONString());
                return HttpUtil.fail("PI_ERROR", piResponse.toJSONString()).toJSONString();
            }

            logger.info("MYSE-09 成功");
            return piResponse.toJSONString();

        } catch (Exception e) {
            logger.error("MYSE-09 执行异常", e);
            return HttpUtil.fail("INTERNAL_ERROR", e.getMessage()).toJSONString();
        }
    }
}
