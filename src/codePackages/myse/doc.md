# mySE 与 SAP 集成

代码包 `other.xsy.myse` 负责 mySE 和 SAP 之间的业务请求、单据同步和附件处理。

## 接口索引

所有接口使用 POST，完整路径由 `/rest/data/v2.0/scripts/api/myse` 和下表的相对路径组成。入口通过 `@RestBeanParam(name = "json")` 接收请求体。各接口沿用各自的响应结构。表中 SAP 函数名取自对应业务类的说明。

| 编号 | 相对路径 | 用途 | 业务实现 |
| --- | --- | --- | --- |
| MYSE-01 | `/pa/query` | P&A 价格货期查询 `Z_BAPI_PAMULTIPLE` | [Myse01PaQueryService](other/xsy/myse/apis/price/Myse01PaQueryService.java) |
| MYSE-02 | `/quotation/simulate` | 报价模拟 `Z_BAPI_SIMULATE_QUOTATION` | [Myse02QuotationSimulateService](other/xsy/myse/apis/quotation/Myse02QuotationSimulateService.java) |
| MYSE-03 | `/quotation/create` | 报价创建 `Z_BAPI_QUOTATION_ENTRY` | [Myse03QuotationCreateService](other/xsy/myse/apis/quotation/Myse03QuotationCreateService.java) |
| MYSE-04 | `/order/create-from-quotation` | 报价转订单 | [Myse04QuotationToOrderService](other/xsy/myse/apis/quotation/Myse04QuotationToOrderService.java) |
| MYSE-05 | `/order/simulate` | 订单模拟 `Z_BAPI_SIMULATE_SALESORDER_NEW` | [Myse05OrderSimulateService](other/xsy/myse/apis/order/Myse05OrderSimulateService.java) |
| MYSE-06 | `/order/create` | 订单创建 `Z_BAPI_CREATE_SALESORDER_NEW` | [Myse06OrderCreateService](other/xsy/myse/apis/order/Myse06OrderCreateService.java) |
| MYSE-07 | `/order/modify/simulate` | 订单变更模拟 `Z_BAPI_ORDERMODIF_VALIDATION` | [Myse07OrderModifySimulateService](other/xsy/myse/apis/order/Myse07OrderModifySimulateService.java) |
| MYSE-08 | `/order/modify/confirm` | 订单变更确认 `Z_BAPI_ORDERMODIF_RELEASE` | [Myse08OrderModifyConfirmService](other/xsy/myse/apis/order/Myse08OrderModifyConfirmService.java) |
| MYSE-09 | `/credit/query` | 信用额度查询 `Z_RFC_CALL_CREDIT_LIMITE_NEW` | [Myse09CreditQueryService](other/xsy/myse/apis/order/Myse09CreditQueryService.java) |
| MYSE-10 | `/order/shipping-schedule` | 订单发运计划 `Z_ORDER_STAT_SHIP_SCHED_NEW` | [Myse10ShippingScheduleService](other/xsy/myse/apis/order/Myse10ShippingScheduleService.java) |
| MYSE-11 | `/master-data/material` | 接收物料主数据 | [MaterialService](other/xsy/myse/apis/material/MaterialService.java) |
| MYSE-12 | `/master-data/price-condition` | 接收价格条件 | [PriceConditionService](other/xsy/myse/apis/price/PriceConditionService.java) |
| MYSE-13 | `/master-data/customer` | 接收客户主数据 | [CustomerMasterService](other/xsy/myse/apis/customer/CustomerMasterService.java) |
| MYSE-14 | `/quotation/push` | 接收报价单 | [QuotationPushService](other/xsy/myse/apis/quotation/QuotationPushService.java) |
| MYSE-15 | `/order/push` | 接收销售订单 | [OrderPushService](other/xsy/myse/apis/order/OrderPushService.java) |
| MYSE-16 | `/invoice/push` | 接收形式发票 | [InvoiceService](other/xsy/myse/apis/invoice/InvoiceService.java) |
| MYSE-17 | `/document/delivery-note` | 接收发货单和装箱单 | [DeliveryNoteService](other/xsy/myse/apis/delivery/DeliveryNoteService.java) |
| MYSE-18 | `/document/pdf` | 接收 PDF 附件 | [Myse18PdfPushService](other/xsy/myse/apis/document/Myse18PdfPushService.java) |
| MYSE-19 | `/quotation/reject` | 报价拒单 | [Myse19QuotationRejectService](other/xsy/myse/apis/quotation/Myse19QuotationRejectService.java) |
| MYSE-20 | `/customer/default-salesorg` | 查询客户默认销售组织 | [Myse20DefaultSalesOrgService](other/xsy/myse/apis/customer/Myse20DefaultSalesOrgService.java) |
| MYSE-36 | `/customer/push` | 推送客户启用状态 | [Myse36CustomerPushService](other/xsy/myse/apis/customer/Myse36CustomerPushService.java) |

## 从哪里开始读代码

- [apis](other/xsy/myse/apis) 下的 `Myse*Api` 声明路由并调用业务服务。用 [ApiLog](other/xsy/myse/utils/ApiLog.java) 的接口编号和 `trace` 关联入口摘要、出参和耗时。
- 处理批量推送时，先从对应的 `Service` 看处理顺序。`Repository` 批量查询关联数据，`Mapper` 负责字段映射，`Writer` 写入并回填 ID。
- [apis/push](other/xsy/myse/apis/push) 供报价和订单推送复用。[SapDocumentParser](other/xsy/myse/apis/push/SapDocumentParser.java) 处理单头和明细归属。[PushQueries](other/xsy/myse/apis/push/PushQueries.java) 查询关联记录。[PushBatchWriter](other/xsy/myse/apis/push/PushBatchWriter.java) 对齐逐行写入结果，保留不同单据的写入权限。
- [SapEnvelope](other/xsy/myse/utils/SapEnvelope.java) 处理形式发票和发货单的 `T_OUTPUT` 包装、单条兼容字段和批量响应。
- [PiConfig](other/xsy/myse/utils/PiConfig.java) 按 `systemConfig__c.sys_number__c` 读取并缓存 PI 的地址和令牌。排查选型 XML 时需要区分 MYSE-02 的独立配置与 MYSE-03 的 `MYSE-SCHNEIDER`。

## 容易混淆的业务规则

| 场景 | 现有行为 |
| --- | --- |
| MYSE-14 / MYSE-15 | 报价默认操作为 `U`，订单默认为 `A`。收到 `D` 时，报价记录日志，订单执行删除。多单头场景仅处理归属明确的明细。 |
| 推送写入失败 | MYSE-14 和 MYSE-15 的成功响应不能证明每行都写入成功。按单号查主单、明细、源报价回写及通知日志。 |
| MYSE-17 | 按装箱行的 `POSNR` 匹配发货行的 `LINENUMBER`，消除行号补零差异。 |
| MYSE-18 | 先解码附件，按单据类型确定挂载对象。PDF 解码、文本处理与附件关联分别维护。 |

## 其他执行入口

- MYSE-04 提交 [qtTOsoFutureTask](other/xsy/myse/apis/qtTOsoFutureTask.java) 处理报价转订单。
- [scriptTrigger.xml](scriptTrigger.xml) 注册客户更新后的 [AccountEnablePushTrigger](other/xsy/myse/flows/AccountEnablePushTrigger.java)，由触发器判断启用状态变化并调用客户推送服务。
- [InvoiceDeliveryScheduleJob](other/xsy/myse/schedules/InvoiceDeliveryScheduleJob.java) 提交 [InvoiceDeliveryBatchJob](other/xsy/myse/schedules/InvoiceDeliveryBatchJob.java)，补齐形式发票缺失的发货单关联。运行时间由平台调度配置决定。
