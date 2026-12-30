package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.RequestMethod;
import com.rkhd.platform.sdk.api.annotations.RestApi;
import com.rkhd.platform.sdk.api.annotations.RestBeanParam;
import com.rkhd.platform.sdk.api.annotations.RestMapping;
import other.xsy.myse.apis.customer.Myse36CustomerPushService;
import other.xsy.myse.utils.ApiLog;

@RestApi(baseUrl = "/myse")
public class Myse36CustomerPushApi {
    @RestMapping(value = "/customer/push", method = RequestMethod.POST)
    public String execute(@RestBeanParam(name = "json") String body) {
        return ApiLog.invoke("MYSE-36", body, () -> new Myse36CustomerPushService().execute(body));
    }

    /** 兼容旧的 Java 调用入口。 */
    public static String pushCustomer(Long accountId, Long salesOrgId) {
        return Myse36CustomerPushService.pushCustomer(accountId, salesOrgId);
    }
}
