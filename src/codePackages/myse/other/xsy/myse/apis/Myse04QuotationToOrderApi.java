package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.quotation.Myse04QuotationToOrderService;

/** REST 入口，处理逻辑位于 quotation 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse04QuotationToOrderApi extends Myse04QuotationToOrderService {
    @RestMapping(value = "/order/create-from-quotation", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-04", body, () -> super.execute(body));
    }
}
