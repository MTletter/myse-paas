package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.quotation.Myse19QuotationRejectService;

/** REST 入口，处理逻辑位于 quotation 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse19QuotationRejectApi extends Myse19QuotationRejectService {
    @RestMapping(value = "/quotation/reject", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-19", body, () -> super.execute(body));
    }
}
