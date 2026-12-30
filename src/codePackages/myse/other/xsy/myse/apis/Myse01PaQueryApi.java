package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.RequestMethod;
import com.rkhd.platform.sdk.api.annotations.RestApi;
import com.rkhd.platform.sdk.api.annotations.RestBeanParam;
import com.rkhd.platform.sdk.api.annotations.RestMapping;
import other.xsy.myse.apis.price.Myse01PaQueryService;
import other.xsy.myse.utils.ApiLog;

@RestApi(baseUrl = "/myse")
public class Myse01PaQueryApi {
    @RestMapping(value = "/pa/query", method = RequestMethod.POST)
    public String execute(@RestBeanParam(name = "json") String body) {
        return ApiLog.invoke("MYSE-01", body, () -> new Myse01PaQueryService().execute(body));
    }
}
