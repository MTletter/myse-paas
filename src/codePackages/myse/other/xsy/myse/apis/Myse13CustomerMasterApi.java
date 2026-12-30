package other.xsy.myse.apis;

import com.rkhd.platform.sdk.api.annotations.RequestMethod;
import com.rkhd.platform.sdk.api.annotations.RestApi;
import com.rkhd.platform.sdk.api.annotations.RestBeanParam;
import com.rkhd.platform.sdk.api.annotations.RestMapping;
import com.rkhd.platform.sdk.data.model.Account;
import com.rkhd.platform.sdk.data.model.Department;
import other.xsy.myse.apis.customer.CustomerMasterService;
import other.xsy.myse.utils.ApiLog;

@RestApi(baseUrl = "/myse")
public class Myse13CustomerMasterApi {
    @RestMapping(value = "/master-data/customer", method = RequestMethod.POST)
    public String execute(@RestBeanParam(name = "json") String body) {
        return ApiLog.invoke("MYSE-13", body, () -> new CustomerMasterService().execute(body));
    }

    /** 兼容直接调用此方法的历史代码。 */
    public Department buildFirstPushDepartment(Account account, String kunnr, Long accountId, Long busiType) {
        return new CustomerMasterService().buildFirstPushDepartment(account, kunnr, accountId, busiType);
    }
}
