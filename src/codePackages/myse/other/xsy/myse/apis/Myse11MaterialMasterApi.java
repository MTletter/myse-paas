package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.*;
import other.xsy.myse.apis.material.MaterialService;

/** REST 入口，领域处理位于 material 子包。 */
@RestApi(baseUrl = "/myse")
public class Myse11MaterialMasterApi extends MaterialService {
    @RestMapping(value = "/master-data/material", method = RequestMethod.POST)
    @Override
    public String execute(@RestBeanParam(name = "json") String body) {
        return other.xsy.myse.utils.ApiLog.invoke("MYSE-11", body, () -> super.execute(body));
    }
}
