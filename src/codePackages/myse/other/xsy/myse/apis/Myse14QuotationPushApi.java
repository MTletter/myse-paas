package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.quotation.QuotationPushService;

/** REST 入口，领域处理位于 quotation 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse14QuotationPushApi extends QuotationPushService {
    @RestMapping(value = "/quotation/push", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-14", body, () -> super.execute(body));
    }
}
