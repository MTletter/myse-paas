package other.xsy.myse.apis.push;

import com.rkhd.platform.sdk.data.model.MessageCenter__c;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.model.BatchOperateResult;
import com.rkhd.platform.sdk.service.XObjectService;

import java.util.List;

/** 站内通知的公共字段和批量写入。收件人、触发时机由各业务判断。 */
public final class PushNotifications {
    private static final Logger logger = LoggerFactory.getLogger();
    private static final int MSG_UNREAD = 2;
    public static final int STATUS_CHANGED = 6;

    private final String tag;
    private final Long entityType;

    public PushNotifications(String tag, Long entityType) {
        this.tag = tag;
        this.entityType = entityType;
    }

    public MessageCenter__c create(String name, String content, Long accountId, Long ownerId,
                                   String dataId, String objectKey, Integer msgType) {
        MessageCenter__c mc = new MessageCenter__c();
        mc.setEntityType(entityType);
        mc.setName(name);
        mc.setAccount__c(accountId);
        mc.setPublishTime__c(System.currentTimeMillis());
        mc.setContent__c(content);
        mc.setMessageType__c(msgType);
        mc.setDataId__c(dataId);
        mc.setObjectKey__c(objectKey);
        mc.setOwnerId(ownerId);
        mc.setIsRead__c(MSG_UNREAD);
        logger.info(tag + " 消息中心通知: name=" + name + ", content=" + content
                + ", accountId=" + accountId + ", ownerId=" + ownerId);
        return mc;
    }

    /** 批量写入消息中心记录（分批，失败只记日志不影响主流程）。 */
    public void insertAll(List<MessageCenter__c> list) {
        if (list == null || list.isEmpty()) {
            return;
        }
        for (int from = 0; from < list.size(); from += PushBatchWriter.BATCH_SIZE) {
            List<MessageCenter__c> part = list.subList(from, Math.min(from + PushBatchWriter.BATCH_SIZE, list.size()));
            try {
                BatchOperateResult br = XObjectService.instance().insert(part, true);
                logger.info(tag + " 消息中心通知写入: 条数=" + part.size() + " success=" + br.getSuccess()
                        + " err=" + br.getErrorMessage());
            } catch (Exception e) {
                logger.error(tag + " 消息中心通知写入失败 条数=" + part.size() + " err=" + e.getMessage(), e);
            }
        }
    }
}
