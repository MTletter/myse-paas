package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.order.Myse10ShippingScheduleService;

/** REST 入口，处理逻辑位于 order 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse10ShippingScheduleApi extends Myse10ShippingScheduleService {
    @RestMapping(value = "/order/shipping-schedule", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-10", body, () -> super.execute(body));
    }
}
