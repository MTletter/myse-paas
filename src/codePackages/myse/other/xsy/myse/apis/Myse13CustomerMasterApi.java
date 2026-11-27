package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.customer.CustomerMasterService;

/** REST 入口，领域处理位于 customer 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse13CustomerMasterApi extends CustomerMasterService {
    @RestMapping(value = "/master-data/customer", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-13", body, () -> super.execute(body));
    }
}
