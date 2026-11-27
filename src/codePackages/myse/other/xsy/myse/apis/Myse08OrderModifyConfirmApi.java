package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.order.Myse08OrderModifyConfirmService;

/** REST 入口，处理逻辑位于 order 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse08OrderModifyConfirmApi extends Myse08OrderModifyConfirmService {
    @RestMapping(value = "/order/modify/confirm", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-08", body, () -> super.execute(body));
    }
}
