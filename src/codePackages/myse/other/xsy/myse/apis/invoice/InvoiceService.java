package other.xsy.myse.apis.invoice;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import other.xsy.myse.utils.HttpUtil;

import java.util.*;

import other.xsy.myse.apis.*;

/** 请求处理阶段编排；保持原接口处理顺序与异常规则。 */
public class InvoiceService extends InvoiceSupport {
    final InvoiceRepository repository = new InvoiceRepository(this);
    final InvoiceMapper mapper = new InvoiceMapper(this);
    final InvoiceWriter writer = new InvoiceWriter(this);

    public String execute(String body) {
        try {
            JSONObject root = JSON.parseObject(body);

            List<JSONObject> containers = splitContainers(root);

            // ====== 批量预取：整批报文的关联 id 一次查完，循环内不再查库 =====
            RefCache cache = repository.prefetch(containers);

            // ====== 阶段 B：解析（只构造对象，不落库）======
            List<PreparedInvoice> prepared = new ArrayList<>();
            for (JSONObject container : containers) {
                PreparedInvoice one = mapper.prepareInvoice(container, cache);
                if (one != null) {
                    prepared.add(one);
                }
            }

            // ====== 阶段 C：批量落库（主记录 / 明细 / 删除，全部批量）======
            writer.batchUpsertMain(prepared, cache);
            writer.batchSyncDetails(prepared, cache);
            writer.batchDeleteInvoices(prepared, cache);

            // ====== 阶段 D：组装结果 =====
            JSONArray results = new JSONArray();
            JSONObject firstResult = null;
            for (PreparedInvoice p : prepared) {
                results.add(p.result);
                if (firstResult == null) {
                    firstResult = p.result;
                }
            }
            if (results.isEmpty()) {
                return HttpUtil.fail("PARAM_ERROR", "发票号(E_DOCNUMBER)不能为空").toJSONString();
            }

            JSONObject data = new JSONObject();
            if (firstResult != null) {
                // 顶层保留第一条的结果字段（向后兼容：老前端单条场景直接读顶层）
                for (String key : firstResult.keySet()) {
                    data.put(key, firstResult.get(key));
                }
            }
            data.put("total", results.size());
            data.put("results", results);
            logger.info("MYSE-16 批量处理完成: 单据数=" + results.size());
            return HttpUtil.success(data).toJSONString();

        } catch (Exception e) {
            logger.error("MYSE-16 推送形式发票处理异常", e);
            return HttpUtil.fail("INTERNAL_ERROR", e.getMessage()).toJSONString();
        }
    }
}
