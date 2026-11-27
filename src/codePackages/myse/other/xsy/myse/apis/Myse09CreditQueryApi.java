package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.order.Myse09CreditQueryService;

/** REST 入口，处理逻辑位于 order 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse09CreditQueryApi extends Myse09CreditQueryService {
    @RestMapping(value = "/credit/query", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-09", body, () -> super.execute(body));
    }
}
