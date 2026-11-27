package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.order.OrderPushService;

/** REST 入口，领域处理位于 order 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse15OrderPushApi extends OrderPushService {
    @RestMapping(value = "/order/push", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-15", body, () -> super.execute(body));
    }
}
