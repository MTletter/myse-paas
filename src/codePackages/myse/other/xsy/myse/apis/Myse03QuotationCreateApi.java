package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.quotation.Myse03QuotationCreateService;

/** REST 入口，处理逻辑位于 quotation 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse03QuotationCreateApi extends Myse03QuotationCreateService {
    @RestMapping(value = "/quotation/create", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-03", body, () -> super.execute(body));
    }
}
