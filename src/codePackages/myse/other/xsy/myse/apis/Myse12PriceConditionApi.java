package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.price.PriceConditionService;

/** REST 入口，领域处理位于 price 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse12PriceConditionApi extends PriceConditionService {
    @RestMapping(value = "/master-data/price-condition", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-12", body, () -> super.execute(body));
    }
}
