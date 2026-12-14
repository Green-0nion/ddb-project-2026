# 项目技术报告（<姓名>）

> 姓名：`<姓名>`　学号：`<学号>`　负责模块：TM（事务管理器）、WC（工作流控制器）
>
> 提交前请把文件名改为 `技术报告-<姓名>.md`，并补充个人体会等个性化内容。

## 1. 我负责的工作

我负责集中式两阶段提交的协调者与系统对外的统一入口，具体包括：

- `TransactionManagerImpl`：事务生命周期、2PC 状态机、决策日志、重启恢复、后台重发；
- `WorkflowControllerImpl`：31 个接口方法的校验、路由、跨 RM 编排与测试接口；
- `TmLog`、`TxRecord`：日志格式与内存中的事务记录；
- 与成员B 共同定义 T7 故障注入用例的预期行为，撰写 README 的 2PC 章节。

## 2. 事务管理器的设计

### 2.1 状态机

每个事务在 TM 内存中对应一个 `TxRecord`：

```
ACTIVE --commit()--> PREPARING --all vote yes--> COMMITTED --all ack--> END(日志)
   |                     |                          |
   |                     +--任一失败/异常--> ABORTED --all ack--> END(日志)
   +--abort()/voteAbort()--> ABORTED
```

`TxRecord` 同时记录参与者名称到 stub 的映射、是否已写决策、是否仍有未确认的决策。
状态字段只在 `synchronized (rec)` 内读写；耗时的 RMI 调用放在锁外，避免一个慢参与者
阻塞其他事务的状态查询。

### 2.2 为什么先写日志再发消息

`commit` 的决策块是正确性的核心：

1. 所有参与者 `prepare` 成功后，状态仍是 PREPARING；
2. 在 `synchronized (rec)` 中先 `log.append("COMMIT xid")`，`append` 内部
   `FileDescriptor.sync()`，返回后才把状态设为 COMMITTED；
3. 然后才向参与者发送 `commit`。

如果在这之前崩溃，日志中没有决策，恢复时安全地中止；如果在这之后崩溃，日志中已有
COMMIT，恢复时重发。无论何时崩溃，都不会出现“一部分 RM 提交、另一部分 RM 回滚”。
这正是 T7d/T7e 验证的行为。

### 2.3 恢复

TM 启动时读取 `tm.log`：

- 对每个 xid 收集参与者、决策、是否 END；
- 已 END 的事务忽略；未 END 且有 COMMIT → COMMITTED，否则 → ABORTED（无决策时中止是安全的）；
- `nextXid = max(xid)+1`，避免复用旧 xid。

恢复线程每 2 秒扫描一次仍未完成的事务，重新从 registry 解析 RM stub 并重发
commit/abort；全部确认后写 END。RM 可能还没重启，因此失败后保留 pending，下一轮再试。
RM 侧 `commit` 是幂等的（先查内存上下文，再查 tx 文件），重复投递不会重复修改数据。

### 2.4 状态查询与异常语义

`status(xid)` 返回 UNKNOWN/ACTIVE/COMMITTED/ABORTED。已结束的事务不再持有 stub，
但记录保留在内存中，客户端晚到的查询仍能得到 COMMITTED/ABORTED，而不是误判为 UNKNOWN。
WC 据此决定抛 `TransactionAbortedException` 还是 `InvalidTransactionException`。

### 2.5 死锁投票

RM 检测到死锁后调用 `voteAbort(xid, rmName)`。TM 若尚未做出决策，就把状态改为 ABORTED
并向所有参与者发 abort；若已经 COMMITTED，则忽略（决策不可逆）。这样死锁牺牲者的
跨 RM 修改也会被统一回滚。

## 3. 工作流控制器的设计

### 3.1 校验与路由

每个业务方法先调用 `checkTransaction(xid)`：

- `tm.status(xid) == ABORTED` → `TransactionAbortedException`；
- 其它非 ACTIVE（含 UNKNOWN、COMMITTED）→ `InvalidTransactionException`；
- 通过后转发到对应 RM。

空参数、负数量等“业务上非法但事务仍可用”的情况返回 `false`/`-1`，不抛异常；这符合
接口注释中“返回值处理影响一致性的操作，异常处理系统性问题”的约定。

### 3.2 跨 RM 编排

单资源预订（`reserveFlight/Room/Car`）：

```
客户行写锁 → 资源扣减并取价（一次写锁） → 写预订单
                                      ├─ 失败（重复预订）：补偿归还库存，事务继续
```

`reserveItinerary`：

```
客户行写锁
→ 航班按 flightNum 排序，逐个“扣减并取价 + 写预订单”
→ 酒店（可选）
→ 租车（可选）
任一步失败：abort 整个事务，返回 false
```

固定加锁顺序（客户 → 航班 → 酒店 → 租车）避免不同客户端之间的交叉死锁；行程在部分
成功后失败时选择 abort，而不是补偿，因为行程通常包含多步且补偿路径更长，abort 更可靠。

`deleteCustomer`：删除客户行后，把返回的预订单按“类型、键”排序，再逐个取消并归还库存；
中途异常则 abort，防止“客户已删除但库存未归还”。

### 3.3 测试接口

`reconnect()` 重新 lookup 五个组件并让各 RM 重新连 TM，用于组件重启后的恢复。
`dieNow(who)` 支持 TM/四个 RM/WC/ALL；各 `dieRM...` 方法把标志转发给对应 RM，
`dieTM...` 转发给 TM。这些方法让测试可以在 2PC 的每个关键点制造真实进程崩溃。

## 4. 正确性论证（摘要）

- **原子性**：决策先刷盘；参与者 prepare 后即使崩溃也可通过 TM 状态决定重放或丢弃；
  未 prepare 的修改只在内存，崩溃即丢失。
- **一致性**：所有库存变化与预订单写入在同一事务内；删除客户级联归还；行程失败整体中止。
- **隔离性**：严格 2PL，锁持有到 commit/abort；写路径一次加写锁，减少升级死锁。
- **持久性**：TM 日志与 RM 影子页都在返回前 fsync；T8 用真实杀进程验证。

## 5. 测试与调试

我主要验证：

- T3 行程的原子性（包含“部分成功后失败”的路径）；
- T4 事务状态异常；
- T7d/T7e：TM 决策前后崩溃；T7h：WC 崩溃后重连；
- 与成员B 一起核对 T7 每个崩溃点的日志内容与恢复顺序。

调试中遇到的两个典型问题：

1. 最初 WC 在预订时先 `queryPrice` 再 `reserveOne`，多个并发事务同时持有读锁再升级，
   触发锁升级死锁，T5 出现大量中止。改为 `reserveOneWithPrice` 一次写锁解决。
2. 事务完成后从 TM 表中删除记录，导致回滚后查询返回 UNKNOWN，WC 抛出
   `InvalidTransactionException` 而不是 `TransactionAbortedException`。改为保留已完成记录
   （只清空参与者 stub）后语义正确。

## 6. 工作量与分工

我承担 TM 与 WC 的设计、实现、联调与相关文档，约占 50%。成员B 负责 RM、持久化、
恢复和测试框架；双方交叉评审代码并共同确定故障用例的预期结果。

## 7. 大模型使用说明

本项目的设计与实现过程中使用了 Claude Code 辅助，具体使用范围、方式和人工核对过程
见 [大模型使用说明.md](大模型使用说明.md)。所有代码均由我阅读、运行测试并理解后才纳入
提交；技术报告由我根据实际实现撰写。

## 8. 收获与不足

- 理解了“先写日志再发消息”对 2PC 恢复的决定性作用，以及幂等重放在工程上的必要性。
- 认识到锁顺序和读后升级是分布式事务里很容易被忽略的死锁来源。
- 不足：TM 日志未做检查点/截断，长时间运行会持续增长；WC 的跨资源补偿路径还可以
  进一步抽象成通用的“事务脚本”。这些在课程规模下可以接受，但值得后续改进。