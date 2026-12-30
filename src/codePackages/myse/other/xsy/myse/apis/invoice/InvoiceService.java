package other.xsy.myse.apis.invoice;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import other.xsy.myse.utils.HttpUtil;
import other.xsy.myse.utils.SapEnvelope;

import java.util.ArrayList;
import java.util.List;

public class InvoiceService extends InvoiceSupport {
    private final InvoiceRepository repository = new InvoiceRepository();
    private final InvoiceMapper mapper = new InvoiceMapper(repository);
    private final InvoiceWriter writer = new InvoiceWriter(repository);

    public String execute(String body) {
        try {
            JSONObject root = JSON.parseObject(body);

            List<JSONObject> containers = SapEnvelope.containers(root, "MYSE-16");

            // 批量预取：整批报文的关联 ID 一次查完，循环内不再查库
            RefCache cache = repository.prefetch(containers);

            List<PreparedInvoice> prepared = new ArrayList<>();
            for (JSONObject container : containers) {
                PreparedInvoice one = mapper.prepareInvoice(container, cache);
                if (one != null) {
                    prepared.add(one);
                }
            }

            writer.batchUpsertMain(prepared, cache);
            writer.batchSyncDetails(prepared, cache);
            writer.batchDeleteInvoices(prepared, cache);

            JSONArray results = new JSONArray(prepared.size());
            for (PreparedInvoice invoice : prepared) {
                results.add(invoice.result);
            }
            return SapEnvelope.response("MYSE-16", "发票号", results, null);
        } catch (Exception e) {
            logger.error("MYSE-16 推送形式发票处理异常", e);
            return HttpUtil.fail("INTERNAL_ERROR", e.getMessage()).toJSONString();
        }
    }
}
