package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.quotation.Myse02QuotationSimulateService;

/** REST 入口，处理逻辑位于 quotation 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse02QuotationSimulateApi extends Myse02QuotationSimulateService {
    @RestMapping(value = "/quotation/simulate", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-02", body, () -> super.execute(body));
    }
}
