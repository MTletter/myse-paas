package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.order.Myse07OrderModifySimulateService;

/** REST 入口，处理逻辑位于 order 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse07OrderModifySimulateApi extends Myse07OrderModifySimulateService {
    @RestMapping(value = "/order/modify/simulate", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-07", body, () -> super.execute(body));
    }
}
