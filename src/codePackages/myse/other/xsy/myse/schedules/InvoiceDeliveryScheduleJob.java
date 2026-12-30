package other.xsy.myse.schedules;

import com.rkhd.platform.sdk.ScheduleJob;
import com.rkhd.platform.sdk.exception.BatchJobException;
import com.rkhd.platform.sdk.log.Logger;
import com.rkhd.platform.sdk.log.LoggerFactory;
import com.rkhd.platform.sdk.param.ScheduleJobParam;
import com.rkhd.platform.sdk.service.BatchJobProService;
import com.rkhd.platform.sdk.task.param.PrepareParam;

/** 平台计划作业入口。由批处理框架分批扫描，避免长时间占用定时任务。 */
public class InvoiceDeliveryScheduleJob implements ScheduleJob {
    private static final Logger logger = LoggerFactory.getLogger();

    @Override
    public void execute(ScheduleJobParam param) {
        try {
            String jobId = BatchJobProService.instance()
                    .addBatchJob(InvoiceDeliveryBatchJob.class, InvoiceDeliveryBatchJob.BATCH_SIZE, new PrepareParam());
            logger.info("MYSE-16 形式发票发货单补偿已提交 jobId=" + jobId);
        } catch (BatchJobException e) {
            logger.error("MYSE-16 形式发票发货单补偿提交失败", e);
            throw new IllegalStateException(e);
        }
    }
}
