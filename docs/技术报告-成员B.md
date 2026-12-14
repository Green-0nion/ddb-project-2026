# 项目技术报告（<姓名>）

> 姓名：`<姓名>`　学号：`<学号>`　负责模块：RM（资源管理器）、持久化与恢复、测试框架
>
> 提交前请把文件名改为 `技术报告-<姓名>.md`，并补充个人体会等个性化内容。

## 1. 我负责的工作

- `AbstractResourceManager`：事务上下文、严格 2PL、2PC 参与者协议、影子页、重启恢复；
- `StockResourceManager`：航班/酒店/租车的库存操作；
- `CustomerResourceManager`：客户与预订操作；
- `StockItem`、`Customer` 数据模型；
- `Cluster` 与 `TestRunner`：真实进程的启停、15 个端到端用例、故障注入；
- 撰写测试用例说明与 README 的持久化章节。

## 2. 资源管理器的事务模型

### 2.1 事务上下文与修改缓冲

每个 RM 用 `ConcurrentHashMap<Integer, TransactionContext>` 保存活动事务，上下文里是
`Map<String, Serializable> changes`：键是业务键（flightNum/location/custName），值是该行
的副本。业务方法通过两个辅助方法访问数据：

- `view(ctx, key)`：优先读事务缓冲区，否则读已提交表；返回只读视图；
- `writable(ctx, key)`：缓冲区没有该行时，从已提交状态 `copy()` 一份放进去，之后只改副本。

因此未提交的修改从不污染已提交状态；`abort` 只需丢弃上下文。`copy()` 是深拷贝
（`Customer.copy()` 复制预订单列表），避免多个事务缓冲区共享可变对象。

### 2.2 自动 enlist 与锁

事务第一次访问某个 RM 时，`beginOperation`：

1. 懒加载执行重启恢复（`ensureRecovered`，只成功执行一次）；
2. `putIfAbsent` 创建上下文；若本次是首次创建，调用 `tm.enlist(xid, this)`；
3. 然后才 `lockManager.lock(xid, name + ":" + key, lockType)`。

先 enlist 再拿锁的顺序保证：即使随后加锁失败/死锁，TM 也已经知道该 RM 是参与者，
能向它发 abort 清理。锁 key 带 RM 名前缀，避免不同表同名键互相冲突。

锁一直持有到事务结束（严格 2PL）。`DeadlockException` 由 `localAbort` 处理：
丢弃上下文、删 tx 文件、释放本 RM 上该事务的全部锁、`tm.voteAbort`，最后抛
`TransactionAbortedException`。

### 2.3 业务操作

库存 RM（三个表共用一套实现）：

- `addResource`：累加到 total/available；`price >= 0` 时覆盖价格，负数保留原价；
- `deleteResource`：只允许删除 available 中的数量，total/available 同步减少；
- `deleteAll`：`available < total`（存在预订）时拒绝；
- `reserveOneWithPrice`：一次写锁内检查、扣减并返回价格；`reserveOne` 复用它；
- `cancelOne`：available 加 1，但不超过 total。

客户 RM：

- `newCustomer` 幂等；`lockCustomer` 提前对客户行加写锁（供 WC 固定加锁顺序）；
- `addReservation` 检查客户存在与重复预订，价格随行保存；
- `deleteCustomer` 返回被删客户的全部预订单（拷贝），供 WC 取消库存；
- `queryBill` 对预订单价格求和。

## 3. 两阶段提交的参与者实现

### 3.1 prepare

- 标志检查：若设置了 `dieBeforePrepare`，直接 `System.exit(1)`；
- 没有上下文（只读事务）或缓冲区为空 → 直接投赞成票，不写文件；
- 否则把缓冲区序列化到 `data/<RM>.tx.<xid>`，`ObjectOutputStream.flush()` 后
  `FileDescriptor.sync()`，再检查 `dieAfterPrepare`，最后投票。

tx 文件是“已准备好”的唯一凭据：即使 RM 在投票后立刻崩溃，重启也能凭它重放。

### 3.2 commit

1. 检查 `dieBeforeCommit`；
2. 从活动上下文取修改；若上下文不存在（RM 重启后 TM 重发），从 tx 文件读；
3. 在 `stateLock` 内应用到已提交表；
4. 写影子页并原子切换 master；
5. 删除 tx 文件、释放该事务全部锁。

第 2 步的“内存 → 文件”回退使 commit 幂等：重复投递时第二次既没有上下文也没有 tx 文件，
只释放锁、不做修改。

### 3.3 abort

检查 `dieBeforeAbort` → 丢弃上下文 → 删除 tx 文件 → 释放锁。没有应用任何修改，天然幂等。

### 3.4 重启恢复

构造函数加载 master 指向的页面。第一次访问（`reconnect` 或任一业务操作）时执行
`ensureRecovered`：

```
for each data/<RM>.tx.<xid>:
    status = tm.status(xid)
    COMMITTED      → 读文件、应用到表、写影子页、删文件
    ABORTED/UNKNOWN→ 直接删文件
    ACTIVE         → 保留文件，等 TM 后续发 commit/abort
    TM 不可达      → 本轮放弃，下次再试
```

`UNKNOWN` 的处理需要谨慎：TM 已完成的事务会在内存保留状态，所以正常情况下不会出现
“TM 说 UNKNOWN 但 RM 有 tx 文件”的已提交场景。若 TM 日志已 END，说明所有参与者都确认过，
该 RM 不可能还留着未处理的 tx 文件。

## 4. 影子页

一次提交的持久化：

1. 在 `stateLock` 内把整个表序列化到新文件 `data/<RM>.page.<n>` 并 fsync；
2. 写 `data/<RM>.master.tmp`（内容是页码）并 fsync；
3. `Files.move(tmp, master, REPLACE_EXISTING, ATOMIC_MOVE)`。

master 永远指向一个完整的页面，崩溃最多损失尚未切换的新页面。只保留最近两份 page 文件，
在 `cleanupOldPages` 中按编号删除更旧的。

## 5. 锁升级死锁与修复

最初的 WC 预订流程是“读价格（READ）→ 扣库存（WRITE）”。两个并发事务同时读同一行后
都想升级为写锁，锁管理器无法同时满足，10 秒后判定死锁，T5 的 5 个并发事务中有 4 个被中止。

修复分两层：

- 增加 `reserveOneWithPrice`：检查、扣减、取价在一个 WRITE 锁内完成；
- 增加 `lockCustomer`：预订前先对客户行加 WRITE 锁，后续 `addReservation` 复用该锁，
  不再发生读→写升级。

配合 WC 中固定的资源加锁顺序，T5 的并发用例全部通过。T6 则用直接 RM 调用刻意构造
交叉加锁，验证死锁检测与全局回滚仍然正确。

## 6. 测试框架

`Cluster` 用 `ProcessBuilder` 启动 7 个独立 JVM，记录 PID 与日志；`start` 通过反复
lookup 等待组件绑定；`stop` 用 `destroyForcibly` 模拟断电；`restart` 重新拉起。
测试自身的 JVM 只作为客户端，因此组件崩溃不会影响测试进程。

`TestRunner` 的每个用例是一个 lambda，失败时打印堆栈并把集群恢复到一个干净状态，
不中断后续用例。故障用例的通用模式：

```
写数据 → 设置 die 标志 → 触发 commit/abort → 等待进程死亡
→ 重启组件 → wc.reconnect() → 用新事务轮询验证数据
```

`eventually` 帮助方法在 30 秒内每 200ms 重试，吸收 TM 后台恢复线程的 2 秒周期。

## 7. 工作量与分工

我承担 RM、持久化/恢复、测试框架与相关文档，约占 50%。成员A 负责 TM 与 WC；
接口由双方在 M0 阶段共同冻结，故障用例的预期结果由双方一起讨论确定。

## 8. 大模型使用说明

实现与测试过程中使用了 Claude Code 辅助，具体范围与人工核对方式见
[大模型使用说明.md](大模型使用说明.md)。所有提交的代码都经过运行测试与逐行阅读，
我能解释每个恢复分支和数据文件格式。

## 9. 收获与不足

- 对“修改缓冲区 + prepare 落盘 + 幂等 commit”这套参与者模型有了完整实现经验。
- 理解了重启恢复最难的不是正常路径，而是各种“状态未知”的边界：TM 不可达、tx 文件
  存在但 TM 已结束、重复投递等。
- 不足：影子页每次提交都重写整张表，数据量大时成本高；可以用页级/行级日志改进。
  TM 日志同样没有截断机制。这些在课程数据规模下不影响正确性。