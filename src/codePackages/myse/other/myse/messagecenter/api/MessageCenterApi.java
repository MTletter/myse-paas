package other.myse.messagecenter.api;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.rkhd.platform.sdk.api.annotations.RequestMethod;
import com.rkhd.platform.sdk.api.annotations.RestApi;
import com.rkhd.platform.sdk.api.annotations.RestBeanParam;
import com.rkhd.platform.sdk.api.annotations.RestMapping;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.model.QueryResult;
import com.rkhd.platform.sdk.model.XObject;
import com.rkhd.platform.sdk.service.XObjectService;
import com.rkhd.platform.sdk.service.XoqlService;
import other.myse.messagecenter.utils.HttpUtil;
import other.myse.messagecenter.utils.PermissionChangeGuard;
import other.myse.messagecenter.utils.SubscriptionMessageScope;
import other.myse.messagecenter.utils.TodoMessageScope;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 消息中心列表查询接口
 * <p>
 * 从 messageCenter__c（消息中心）分页查询，支持筛选：
 * - 客户id（account__c）：必传。待解单按客户过滤，待确认、待审批和订阅消息还须匹配当前登录用户，公告全租户共享
 * - 是否已读（isRead__c）：1=是 2=否，个人消息和公告都适用
 * - 消息类型（messageType__c）：可选，传选项码值（1待办事项/2订阅信息/3转单通知/4公告通知/5权限变更）
 * - 发布时间范围（publishTime__c）：传开始/结束毫秒时间戳
 * - 标题(name) + 通知内容(content__c) 模糊搜索（contains，OR 关系）
 * 按发布时间倒序返回。unreadCount 统计当前查询范围内的个人未读消息，独立于 isRead 和分页。
 * </p>
 * <p>messageType 入参兼容三种写法：单个整数 {"messageType":1}、数组 {"messageType":[1,2]}、
 * 逗号分隔字符串 {"messageType":"1,2"}。没有有效选项码时不筛消息类型。</p>
 * <p>销售易 API 路径：POST /rest/data/v2.0/scripts/api/messagecenter/list</p>
 * <p>
 * 注意：销售易 XOQL 的 LIKE 仅支持前缀匹配（xxx%），且富文本字段不支持 LIKE，
 * 因此“标题/内容模糊搜索”在 Java 端对查询出的候选集做 contains 过滤后，再排序分页。
 * </p>
 */
@RestApi(baseUrl = "/messagecenter")
public class MessageCenterApi  {

    private static final Logger logger = LoggerFactory.getLogger();

    /** 日志统一前缀，便于线上按接口检索 */
    private static final String TAG = "MessageCenter";

    private static final int MAX_PAGE_SIZE = 200;
    private static final long ANNOUNCEMENT_TYPE = 4L;
    private static final int UNREAD = 2;
    // 关键字搜索时先取候选集，再在 Java 中匹配标题和内容。
    private static final int KEYWORD_CANDIDATE_LIMIT = 2000;

    @RestMapping(value = "/list", method = RequestMethod.POST)
    public String execute(@RestBeanParam(name = "json") String body) {
        String response = handleExecute(body);
        logger.info("MessageCenterApi.execute 出参: " + response);
        return response;
    }

    private String handleExecute(String body) {
        try {
            // 权限变化守卫：命中租户级缓存的变更标记 → 返回权限变化，不进入业务逻辑
            String guard = PermissionChangeGuard.checkPermissionChanged(TAG);
            if (guard != null) {
                return guard;
            }
            if (body == null || body.isEmpty()) {
                return HttpUtil.fail("PARAM_EMPTY", "请求体不能为空").toJSONString();
            }

            JSONObject requestBody = JSON.parseObject(body);
            logger.info("requestBody:"+requestBody);
            int pageNum = requestBody.getIntValue("pageNum");
            int pageSize = requestBody.getIntValue("pageSize");
            if (pageNum <= 0) {
                pageNum = 1;
            }
            if (pageSize <= 0) {
                pageSize = 10;
            }
            if (pageSize > MAX_PAGE_SIZE) {
                pageSize = MAX_PAGE_SIZE;
            }

            // 客户 id 必传，个人待办和订阅消息的收件人以当前登录用户为准。
            // accountId 支持多选：{"accountId":[1,2]} / {"accountId":"1,2"} / {"accountIds":[1,2]} / 单值 1
            List<Long> accountIds = parseIdList(requestBody.containsKey("accountIds")
                    ? requestBody.get("accountIds") : requestBody.get("accountId"));
            if (accountIds.isEmpty()) {
                return HttpUtil.fail("PARAM_ERROR", "accountId 为必传参数（支持多选）").toJSONString();
            }

            Integer isRead = requestBody.containsKey("isRead") ? requestBody.getInteger("isRead") : null;
            boolean filterByRead = isRead != null && isRead > 0;
            List<Long> messageTypes = parseIdList(requestBody.get("messageType"));
            Long publishStartTime = requestBody.containsKey("publishStartTime") ? requestBody.getLong("publishStartTime") : null;
            Long publishEndTime = requestBody.containsKey("publishEndTime") ? requestBody.getLong("publishEndTime") : null;
            String keyword = requestBody.getString("keyword");
            String kw = (keyword != null && !keyword.trim().isEmpty()) ? keyword.trim() : null;

            // 先确定可见范围，再统一应用类型和时间筛选。
            List<String> baseConditions = new ArrayList<>();
            String recipient = "account__c IN (" + joinIds(accountIds) + ")";
            boolean includeAnnouncements = messageTypes.isEmpty() || messageTypes.contains(ANNOUNCEMENT_TYPE);
            if (includeAnnouncements) {
                recipient = "(" + recipient + " OR messageType__c = " + ANNOUNCEMENT_TYPE + ")";
            }
            baseConditions.add(recipient);
            Long userId = PermissionChangeGuard.currentUserId(TAG);
            baseConditions.add(TodoMessageScope.forUser(userId));
            baseConditions.add(SubscriptionMessageScope.forUser(userId));
            if (!messageTypes.isEmpty()) {
                baseConditions.add("messageType__c IN (" + joinIds(messageTypes) + ")");
            }
            if (publishStartTime != null) {
                baseConditions.add("publishTime__c >= " + publishStartTime);
            }
            if (publishEndTime != null) {
                baseConditions.add("publishTime__c <= " + publishEndTime);
            }

            String baseWhere = " WHERE " + String.join(" AND ", baseConditions);
            String fields = "SELECT id, name, content__c, messageType__c, publishTime__c, isRead__c,"
                    + " dataId__c, objectKey__c, account__c FROM messageCenter__c";

            List<JSONObject> list = new ArrayList<>();
            long total;
            long unreadCount = 0;

            if (kw != null) {
                // 标题和富文本搜索使用同一批候选记录统计未读，再筛出列表所需的已读状态。
                String sql = fields + baseWhere + " LIMIT " + KEYWORD_CANDIDATE_LIMIT;
                logger.info(TAG + " 消息列表 SQL: " + sql);
                QueryResult<XObject> qr = XObjectService.instance().query(sql, true);
                List<XObject> matched = new ArrayList<>();
                if (qr != null && qr.getRecords() != null) {
                    for (XObject r : qr.getRecords()) {
                        if (getStr(r, "name").contains(kw) || getStr(r, "content__c").contains(kw)) {
                            Integer rowRead = getInt(r, "isRead__c");
                            if (Integer.valueOf(UNREAD).equals(rowRead)) {
                                unreadCount++;
                            }
                            if (!filterByRead || isRead.equals(rowRead)) {
                                matched.add(r);
                            }
                        }
                    }
                }
                // 按发布时间倒序
                matched.sort((a, b) -> Long.compare(asLong(b, "publishTime__c"), asLong(a, "publishTime__c")));
                total = matched.size();
                int from = (pageNum - 1) * pageSize;
                int to = Math.min(from + pageSize, matched.size());
                for (int i = from; i < to; i++) {
                    list.add(convert(matched.get(i)));
                }
            } else {
                // 无关键字：纯 SQL 分页统计 + 列表
                // 总数用 XOQL count(1)：XObject 查询不支持取总数（老板 2026-10-21 明确）
                String listWhere = baseWhere;
                if (filterByRead) {
                    listWhere += " AND isRead__c = " + isRead;
                }
                String countSql = "SELECT count(1) FROM messageCenter__c";
                total = countBySql(countSql + listWhere);
                if (Integer.valueOf(UNREAD).equals(isRead)) {
                    unreadCount = total;
                } else {
                    unreadCount = countBySql(countSql + baseWhere + " AND isRead__c = " + UNREAD);
                }

                int offset = (pageNum - 1) * pageSize;
                String listSql = fields + listWhere
                        + " ORDER BY publishTime__c DESC LIMIT " + offset + ", " + pageSize;
                logger.info(TAG + " 消息列表 SQL: " + listSql);

                QueryResult result = XObjectService.instance().query(listSql);

                if (result != null && result.getRecords() != null) {
                    for (Object o : result.getRecords()) {
                        list.add(convert((XObject) o));
                    }
                }
            }

            JSONObject data = new JSONObject();
            data.put("total", total);
            data.put("unreadCount", unreadCount);
            data.put("pageNum", pageNum);
            data.put("pageSize", pageSize);
            data.put("list", list);

            logger.info("MessageCenter list 完成, userId=" + userId + " accountIds=" + accountIds
                    + " pageNum=" + pageNum + " pageSize=" + pageSize
                    + " isRead=" + isRead + " total=" + total + " unreadCount=" + unreadCount
                    + " returned=" + list.size() + " keyword=" + kw);

            return HttpUtil.success(data).toJSONString();

        } catch (Exception e) {
            logger.error("MessageCenter list 执行异常", e);
            return HttpUtil.fail("INTERNAL_ERROR", e.getMessage()).toJSONString();
        }
    }
    /**
     * 解析客户 id 入参：支持多选
     * [1,2] / "1,2" / "[1,2]" / 单值 1 或 "1"，去重并忽略非法值。
     */
    private List<Long> parseIdList(Object val) {
        Set<Long> ids = new LinkedHashSet<>();
        if (val == null) {
            return new ArrayList<>(ids);
        }
        if (val instanceof JSONArray) {
            for (Object o : (JSONArray) val) {
                addId(ids, o);
            }
        } else if (val instanceof String) {
            String s = ((String) val).trim();
            if (s.startsWith("[") && s.endsWith("]")) {
                try {
                    JSONArray arr = JSON.parseArray(s);
                    if (arr != null) {
                        for (Object o : arr) {
                            addId(ids, o);
                        }
                    }
                } catch (Exception e) {
                    logger.warn("MessageCenter accountId 解析失败: " + s);
                }
            } else {
                for (String part : s.split(",")) {
                    addId(ids, part);
                }
            }
        } else {
            addId(ids, val);
        }
        return new ArrayList<>(ids);
    }

    private void addId(Set<Long> ids, Object o) {
        if (o == null) {
            return;
        }
        try {
            long v = (o instanceof Number) ? ((Number) o).longValue() : Long.parseLong(o.toString().trim());
            if (v > 0) {
                ids.add(v);
            }
        } catch (Exception ignore) {
            // 非法值忽略
        }
    }

    /** 拼 IN 条件："1,2,3" */
    private String joinIds(List<Long> ids) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) {
                sb.append(",");
            }
            sb.append(ids.get(i));
        }
        return sb.toString();
    }

    private Integer toInt(Object val) {
        if (val == null) {
            return null;
        }
        if (val instanceof Number) {
            return ((Number) val).intValue();
        }
        String s = val.toString().trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return null;
        }
    }

    private JSONObject convert(XObject r) {
        JSONObject item = new JSONObject();
        Object idObj = r.getAttribute("id");
        item.put("id", idObj == null ? null : idObj.toString());
        item.put("title", getStr(r, "name"));
        item.put("content", getStr(r, "content__c"));
        Integer messageType = getInt(r, "messageType__c");
        item.put("messageType", messageType);
        item.put("messageTypeName", messageType == null ? "" : messageTypeName(messageType));
        Object publishTime = r.getAttribute("publishTime__c");
        item.put("publishTime", publishTime == null ? null : publishTime);
        Integer isRead = getInt(r, "isRead__c");
        item.put("isRead", isRead);
        item.put("isReadName", isRead == null ? "" : isReadName(isRead));
        item.put("dataId__c",getStr(r, "dataId__c"));
        item.put("objectKey__c",getStr(r, "objectKey__c"));
        item.put("account",getStr(r,"account__c"));
        return item;
    }

    private String getStr(XObject r, String key) {
        Object v = r.getAttribute(key);
        return v == null ? "" : v.toString();
    }

    private Integer getInt(XObject r, String key) {
        Object v = r.getAttribute(key);
        if (v == null) {
            return null;
        }
        if (v instanceof Number) {
            return ((Number) v).intValue();
        }
        try {
            return Integer.parseInt(v.toString());
        } catch (Exception e) {
            return null;
        }
    }

    private long asLong(XObject r, String key) {
        Object v = r.getAttribute(key);
        if (v instanceof Number) {
            return ((Number) v).longValue();
        }
        try {
            return v == null ? 0L : Long.parseLong(v.toString());
        } catch (Exception e) {
            return 0L;
        }
    }

    private String messageTypeName(int code) {
        switch (code) {
            case 1:
                return "待办事项";
            case 2:
                return "订阅信息";
            case 3:
                return "转单通知";
            case 4:
                return "公告通知";
            case 5:
                return "权限变更";
            default:
                return "";
        }
    }

    private String isReadName(int code) {
        switch (code) {
            case 1:
                return "是";
            case 2:
                return "否";
            default:
                return "";
        }
    }

    /**
     * 取满足条件的记录总数。
     *
     * <p><b>用 XOQL {@code SELECT count(1)}，不用 XObject 查询</b>（老板 2026-10-21 明确：
     * XObject 查询不支持取总数）。</p>
     *
     * <p>返回结构：{@code data.records[0]["count(1)"]}，值是<b>字符串</b>（如 "18"），需自行转数字。</p>
     */
    private long countBySql(String sql) {
        try {
            QueryResult<JSONObject> rt = XoqlService.instance().query(sql);
            if (rt != null && rt.getRecords() != null && !rt.getRecords().isEmpty()) {
                JSONObject row = rt.getRecords().get(0);
                if (row != null && !row.isEmpty()) {
                    Object v = row.values().iterator().next();
                    if (v != null) {
                        return Long.parseLong(v.toString().trim());
                    }
                }
            }
        } catch (Exception e) {
            logger.error(TAG + " 统计异常, sql=" + sql, e);
        }
        return 0L;
    }
}
