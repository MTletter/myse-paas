package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.RequestMethod;
import com.rkhd.platform.sdk.api.annotations.RestApi;
import com.rkhd.platform.sdk.api.annotations.RestBeanParam;
import com.rkhd.platform.sdk.api.annotations.RestMapping;
import other.xsy.myse.apis.order.Myse10ShippingScheduleService;
import other.xsy.myse.utils.ApiLog;

@RestApi(baseUrl = "/myse")
public class Myse10ShippingScheduleApi {
    @RestMapping(value = "/order/shipping-schedule", method = RequestMethod.POST)
    public String execute(@RestBeanParam(name = "json") String body) {
        return ApiLog.invoke("MYSE-10", body, () -> new Myse10ShippingScheduleService().execute(body));
    }
}
