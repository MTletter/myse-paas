package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.invoice.InvoiceService;

/** REST 入口，领域处理位于 invoice 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse16InvoicePushApi extends InvoiceService {
    @RestMapping(value = "/invoice/push", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-16", body, () -> super.execute(body));
    }
}
