package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.customer.Myse36CustomerPushService;

/** REST 入口，处理逻辑位于 customer 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse36CustomerPushApi extends Myse36CustomerPushService {
    @RestMapping(value = "/customer/push", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-36", body, () -> super.execute(body));
    }
}
