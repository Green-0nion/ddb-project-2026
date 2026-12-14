# 分布式旅游预订系统（Java RMI）

复旦大学《分布式数据库》课程项目。系统由客户端、一个工作流控制器（WC）、一个事务管理器（TM）和四个资源管理器（RM）组成，实现集中式两阶段提交、严格两阶段锁、影子页持久化与故障恢复。

## 1. 快速开始

环境要求：JDK 8 及以上（开发与测试使用 JDK 17，并以 `--release 8` 编译，因此源码语言级别为 Java 8）。无第三方依赖。

```bash
cd project

# 编译到 out/classes
bash scripts/build.sh

# 一条命令跑完整测试套件（会自行启动和杀死所有进程）
bash scripts/test.sh
```

手动启动与演示：

```bash
bash scripts/start-all.sh        # 后台启动 TM、4 个 RM、WC
java -cp out/classes transaction.client.Client        # 运行演示脚本
java -cp out/classes transaction.client.Client shell  # 交互式命令行
bash scripts/stop-all.sh         # 停止全部进程
```

`scripts/start-all.sh` 把日志写到 `out/logs/`、PID 写到 `out/run/`；数据保存在 `data/`。
清空数据库：停止全部进程后执行 `rm -f data/*`。

Windows 下请在 Git Bash 中运行脚本；脚本会自动寻找常见安装位置的 JDK，也可通过 `JAVA_HOME` 或 `JAVA` 环境变量指定。

生成提交压缩包（替换为真实姓名与学号）：

```bash
bash scripts/package.sh 张三 20240001 李四 20240002
```

压缩包生成在项目根目录，文件名与内部顶层目录均为 `分布式数据库课程项目_张三_李四`。脚本会填入文档中的身份信息、按姓名重命名两份技术报告，并排除 `out/` 与运行时 `data/`。

## 2. 目录结构

```
project/
├── conf/ddb.conf                 端口、RMI 主机、数据目录
├── src/
│   ├── lockmgr/                  课程提供的行级锁管理器（未修改）
│   └── transaction/
│       ├── WorkflowController*.java   客户端接口与实现
│       ├── TransactionManager*.java   协调者接口与 2PC 实现
│       ├── ResourceManager.java       RM 公共接口（2PC 参与者 + 故障注入）
│       ├── StockManager.java          航班/酒店/租车 RM 接口
│       ├── CustomerManager.java       客户与预订 RM 接口
│       ├── rm/                        RM 实现：事务上下文、持久化、恢复
│       ├── tm/                        TM 日志与事务记录
│       ├── model/                     表行模型
│       ├── util/                      配置、RMI、fsync 文件工具
│       ├── launcher/                  TM/WC/RM 启动器
│       ├── client/                    演示与交互客户端
│       └── test/                      进程级端到端测试套件
├── scripts/                      编译、测试、启停脚本
├── Makefile
└── docs/                         分工、测试说明、技术报告、LLM 使用说明
```

## 3. 进程与端口

每个组件自带一个 RMI registry，组件崩溃不会带走命名服务。

| 组件 | 绑定名 | 默认端口 | 职责 |
|---|---|---|---|
| TM | `TM` | 8080 | 分配 xid、2PC 协调、决策日志、恢复 |
| WC | `WC` | 8081 | 校验事务、路由业务请求、编排跨 RM 操作 |
| RMFlights | `RMFlights` | 8082 | FLIGHTS 表 |
| RMRooms | `RMRooms` | 8083 | HOTELS 表 |
| RMCars | `RMCars` | 8084 | CARS 表 |
| RMCustomers | `RMCustomers` | 8085 | CUSTOMERS 与 RESERVATIONS |

端口与主机在 [conf/ddb.conf](conf/ddb.conf) 中修改。跨机器部署时把 `rmi.host` 改成服务端 IP，并在各机器上分别启动组件。

## 4. 数据模型

- `FLIGHTS(flightNum, price, numSeats, numAvail)`
- `HOTELS(location, price, numRooms, numAvail)`
- `CARS(location, price, numCars, numAvail)`
- `CUSTOMERS(custName)`
- `RESERVATIONS` 逻辑上属于 RMCustomers，保存在 `Customer` 的预订列表中，含 `custName, resvType, resvKey, price`。

预订价格在预订发生时写入 RESERVATIONS，因此账单不受之后调价影响。
`numAvail` 只在预订/取消时变化；`deleteFlight` 仅允许删除无预订的航班，
`deleteRooms/deleteCars` 只允许删除当前可用的数量。

## 5. 事务与并发

### 5.1 两阶段提交（TM 侧）

1. `start` 分配唯一 xid（大于 0），写 `START` 日志。
2. RM 第一次被访问时向 TM `enlist`，TM 按 RM 名称去重并写 `ENLIST`。
3. `commit`：
   - 阶段一：依次调用所有参与者的 `prepare`。任一失败（异常、投票否）则写 `ABORT` 并向所有参与者发 `abort`，客户端收到 `TransactionAbortedException`。
   - 决策：先把 `COMMIT` 强制刷盘（`FileDescriptor.sync`），再向参与者发送 `commit`。这是恢复正确性的关键。
   - 阶段二：所有参与者确认后写 `END`，事务完成。
4. `abort`：写 `ABORT`（若尚未有决策），通知所有参与者，确认后写 `END`。

### 5.2 参与者侧（RM）

- 每个事务有独立的内存修改缓冲区，业务操作只改缓冲区并持有行锁。
- `prepare` 把缓冲区序列化到 `data/<RM>.tx.<xid>` 并 fsync，然后投赞成票。
- `commit` 把缓冲区应用到内存表，随后写影子页并原子切换主指针；删除 tx 文件、释放锁。
- `abort` 丢弃缓冲区与 tx 文件，释放锁。
- 若 RM 在 `prepare` 之后、`commit` 之前崩溃，重启后读取 tx 文件并向 TM 查询该 xid 的状态：`COMMITTED` 则重放应用，`ABORTED/UNKNOWN` 则丢弃。
- `commit` 可重复执行（先查内存上下文，再查 tx 文件），因此 TM 恢复线程的重发是幂等的。

### 5.3 锁与死锁

业务操作统一通过课程提供的 `lockmgr.LockManager` 加行锁（锁 key 为 `RM名:业务键`），锁持有到事务结束（严格 2PL）。

为避免读后升级造成的死锁，写路径尽量一次加写锁：

- `StockManager.reserveOneWithPrice`：一次写锁内完成"检查库存 + 扣减 + 返回价格"。
- `CustomerManager.lockCustomer`：预订前先对客户行加写锁。
- 跨资源加锁顺序固定为：客户 → 航班（按 flightNum 排序）→ 酒店 → 租车；删除客户时也按 类型/键 排序取消预订，避免交叉死锁。

死锁由锁管理器的 10 秒等待超时检测。发生 `DeadlockException` 时，RM 本地回滚并调用 `TM.voteAbort`，由 TM 全局中止该事务。

### 5.4 跨资源操作

- `reserveFlight/Room/Car`：客户行写锁 → 对应资源扣减（拿锁与价格）→ 写入预订单。若写入预订单失败（如重复预订），补偿性归还库存，事务仍可继续。
- `reserveItinerary`：客户行写锁 → 排序后的多航班 → 酒店 → 租车。任一步失败立即 `abort` 整个事务，保证行程"全有或全无"；客户端收到 `false`，后续操作会收到 `TransactionAbortedException`。
- `deleteCustomer`：删除客户行 → 按固定顺序取消其全部预订、归还库存；中途失败则中止事务，避免出现"客户已删、库存未还"。

## 6. 持久化与恢复

### 6.1 影子页

RM 的提交状态写在 `data/<RM>.page.<n>`；写完并 fsync 后，把页码写入临时主指针文件并原子重命名为 `data/<RM>.master`。旧的两份页面文件保留，启动时按 master 指向加载。master 缺失或页面损坏时以空表启动（并打印错误）。

### 6.2 TM 日志

`data/tm.log` 为追加式、每条 fsync 的文本日志：

```
START   <xid>
ENLIST  <xid> <rmName>
COMMIT  <xid>
ABORT   <xid>
END     <xid>
```

TM 重启时按日志重建未完成事务：

- 有 `COMMIT` 无 `END` → 状态 COMMITTED，后台线程重发 commit；
- 有 `ABORT` 无 `END` → 状态 ABORTED，重发 abort；
- 无任何决策 → 安全地中止。

后台恢复线程每 2 秒扫描一次未完成事务，重新解析 RM stub 并重发决策，直到所有参与者确认。已完成事务的记录保留在内存中（状态可查询），但不再持有参与者 stub。

### 6.3 故障注入

`WorkflowController` 的技术/测试接口可让指定组件在 2PC 的关键点 `System.exit(1)`：

| 方法 | 崩溃点 |
|---|---|
| `dieNow(who)` | 立即退出（TM/RM/WC/ALL） |
| `dieRMAfterEnlist` | RM 完成 enlist 后 |
| `dieRMBeforePrepare` | RM 收到 prepare 前 |
| `dieRMAfterPrepare` | RM 写完 tx 文件、投票后 |
| `dieTMBeforeCommit` | TM 写 COMMIT 日志前 |
| `dieTMAfterCommit` | TM 写 COMMIT 日志后、发送前 |
| `dieRMBeforeCommit` | RM 收到 commit 前 |
| `dieRMBeforeAbort` | RM 收到 abort 前 |

## 7. 测试

`bash scripts/test.sh` 启动真实进程并运行 15 个端到端用例，覆盖：

- T1 管理操作与提交/回滚；
- T2 预订链、账单、删除客户归还库存；
- T3 多资源行程的原子性与部分失败回滚；
- T4 非法 xid、空参数、负数、越界删除、重复提交等；
- T5 并发预订（唯一库存竞争、多线程售票守恒）；
- T6 交叉加锁死锁检测；
- T7a–T7h 每个 2PC 故障注入点；
- T8 全进程崩溃后的持久性与未提交数据丢失。

测试细节与预期结果见 [docs/测试用例说明.md](docs/测试用例说明.md)。

## 8. 设计说明与取舍

- 采用集中式 2PC（课程要求），TM 是唯一决策者；RM 不参与投票以外的协调。
- WC 在每次业务调用前用 `tm.status` 校验 xid：已中止抛 `TransactionAbortedException`，非活动/未知抛 `InvalidTransactionException`。
- 事务完成记录保留在 TM 内存中以便查询状态；日志只追加不压缩，符合课程规模。
- 页面文件按提交次数递增，只保留最近两份，避免磁盘无限增长。
- 所有组件使用现代 RMI 写法：`LocateRegistry.createRegistry` + `rebind/lookup`，不需要 `rmic` 或 stub 文件，也不需要 SecurityManager。

## 9. 交付文档

- [docs/分工说明.md](docs/分工说明.md)
- [docs/测试用例说明.md](docs/测试用例说明.md)
- [docs/技术报告-成员A.md](docs/技术报告-成员A.md)
- [docs/技术报告-成员B.md](docs/技术报告-成员B.md)
- [docs/大模型使用说明.md](docs/大模型使用说明.md)
- [docs/实现方案.md](docs/实现方案.md)（前期设计，含与最终实现的差异说明）