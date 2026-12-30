package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.RequestMethod;
import com.rkhd.platform.sdk.api.annotations.RestApi;
import com.rkhd.platform.sdk.api.annotations.RestBeanParam;
import com.rkhd.platform.sdk.api.annotations.RestMapping;
import other.xsy.myse.apis.price.PriceConditionService;
import other.xsy.myse.utils.ApiLog;

@RestApi(baseUrl = "/myse")
public class Myse12PriceConditionApi {
    @RestMapping(value = "/master-data/price-condition", method = RequestMethod.POST)
    public String execute(@RestBeanParam(name = "json") String body) {
        return ApiLog.invoke("MYSE-12", body, () -> new PriceConditionService().execute(body));
    }
}
