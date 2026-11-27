package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.customer.Myse20DefaultSalesOrgService;

/** REST 入口，处理逻辑位于 customer 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse20DefaultSalesOrgApi extends Myse20DefaultSalesOrgService {
    @RestMapping(value = "/customer/default-salesorg", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-20", body, () -> super.execute(body));
    }
}
