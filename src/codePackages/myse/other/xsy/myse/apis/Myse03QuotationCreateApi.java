package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.RequestMethod;
import com.rkhd.platform.sdk.api.annotations.RestApi;
import com.rkhd.platform.sdk.api.annotations.RestBeanParam;
import com.rkhd.platform.sdk.api.annotations.RestMapping;
import other.xsy.myse.apis.quotation.Myse03QuotationCreateService;
import other.xsy.myse.utils.ApiLog;

@RestApi(baseUrl = "/myse")
public class Myse03QuotationCreateApi {
    @RestMapping(value = "/quotation/create", method = RequestMethod.POST)
    public String execute(@RestBeanParam(name = "json") String body) {
        return ApiLog.invoke("MYSE-03", body, () -> new Myse03QuotationCreateService().execute(body));
    }
}
