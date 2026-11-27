package other.xsy.myse.utils;

import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.service.XoqlService;
import java.util.ArrayList;
import java.util.List;

/** SAP 入站接口共用的 SDK 分页查询；调用方保留各自的分页大小、上限和日志标识。 */
public final class SapPagedQuery {

    private SapPagedQuery() {
    }

    /** baseSql 不含 ORDER BY / LIMIT；按 id 排序，查询异常向调用方传播。 */
    public static List<JSONObject> queryAll(String baseSql, int pageLimit, int maxFetchRows,
                                            String tag, Logger logger) {
        List<JSONObject> all = new ArrayList<>();
        int offset = 0;
        while (offset < maxFetchRows) {
            String sql = baseSql + " ORDER BY id LIMIT " + offset + ", " + pageLimit;
            QueryResult<JSONObject> rt;
            try {
                rt = XoqlService.instance().query(sql);
            } catch (Exception e) {
                logger.error(tag + " 分页查询失败 sql=" + sql, e);
                throw new RuntimeException(e);
            }
            List<JSONObject> recs = rt == null ? null : rt.getRecords();
            int n = recs == null ? 0 : recs.size();
            if (n == 0) {
                break;
            }
            all.addAll(recs);
            offset += n;
            if (n < pageLimit) {
                break;      // 不足一页 → 已取完
            }
        }
        if (offset >= maxFetchRows) {
            logger.warn(tag + " 分页查询达到上限 " + maxFetchRows + " 行，结果可能不完整 sql=" + baseSql);
        }
        return all;
    }
}
