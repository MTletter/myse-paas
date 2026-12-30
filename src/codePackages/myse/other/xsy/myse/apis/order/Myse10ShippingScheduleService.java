package other.xsy.myse.apis.order;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import other.xsy.myse.utils.ApiLog;
import other.xsy.myse.utils.HttpUtil;
import other.xsy.myse.utils.PiConfig;

/**
 * MYSE-10 查询 Shipping Schedule
 * <p>
 * 调用 SAP BAPI：Z_ORDER_STAT_SHIP_SCHED_NEW
 * 方向：mySE → PI → SAP
 * </p>
 *
 * <p><b>销售易 API 路径</b>：/rest/data/v2.0/scripts/api/myse/order/shipping-schedule</p>
 *
 * <p><b>业务说明</b>：查询销售订单指定行的物流配送计划。</p>
 */
public class Myse10ShippingScheduleService {

    private static final Logger logger = LoggerFactory.getLogger();

    public String execute(String body) {
        try {
            if (body == null || body.isEmpty()) {
                return HttpUtil.fail("PARAM_EMPTY", "请求体不能为空").toJSONString();
            }

            JSONObject requestBody = JSON.parseObject(body);
            logger.info("MYSE-10 请求: " + ApiLog.summary(requestBody));
            logger.debug("MYSE-10 请求: " + requestBody.toJSONString());
            PiConfig.Entry pi = PiConfig.get("MYSE-10");

            JSONObject piResponse = HttpUtil.post(pi, requestBody);

            if (piResponse.containsKey("error")) {
                logger.error("MYSE-10 SAP PI 调用失败: " + piResponse.toJSONString());
                return HttpUtil.fail("PI_ERROR", piResponse.getString("message")).toJSONString();
            }

            logger.info("MYSE-10 成功");
            return piResponse.toJSONString();

        } catch (Exception e) {
            logger.error("MYSE-10 执行异常", e);
            return HttpUtil.fail("INTERNAL_ERROR", e.getMessage()).toJSONString();
        }
    }
}
