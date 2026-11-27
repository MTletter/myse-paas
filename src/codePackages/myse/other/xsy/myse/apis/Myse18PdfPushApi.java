package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.document.Myse18PdfPushService;

/** REST 入口，处理逻辑位于 document 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse18PdfPushApi extends Myse18PdfPushService {
    @RestMapping(value = "/document/pdf", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-18", body, () -> super.execute(body));
    }
}
