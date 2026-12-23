# 通过 ADB（免 Root）读取与控制车机车辆数据 — 独立实现指南

> [!IMPORTANT]
> **开源协议告知**
> 本项目根目录读取/数据桥部分按 **MIT License**（Copyright (c) 2026
> TomatoKing-SUN）发布；`control/` 控车部分按 **MIT License**（Copyright
> (c) 2026 ADB Car Control contributors）发布。任何使用、复制、修改、分发、
> 再发布、复刻、移植、集成相关代码、脚本、数据目录、协议说明或实现方法
> 的，均须遵守对应的 [LICENSE](LICENSE)、[NOTICE.md](NOTICE.md) 以及
> [control/LICENSE](control/LICENSE)、[control/NOTICE.md](control/NOTICE.md)：
> 保留版权与许可声明、附上 MIT License 全文、不得删除或规避许可信息。
> 不同意请不要使用。仅用于自有/授权车辆。

> [!WARNING]
> 根目录的读取桥是只读的；`control/` 控车部分会 **改变车窗、空调、座椅、
> 尾门等物理状态**。控车只能在驻车、安全环境、自有/授权车辆上测试，严禁
> 行驶中使用，测试后恢复原值。

> 适用车型：奇瑞 SA8295 / 8155 车机（Android 13 / 11），原厂车辆服务 `com.mega.car.CarService`
> 读取实测：SA8295 Cockpit（`ro.product.name=rocky`，Android 13，kernel 5.15.149），2026-12-19
> 控车实测：SA8295 Cockpit（同平台），仅在该平台验证；SA8155/其他版本需自行验证。
> 配套提供**可直接运行的独立 jar、PC 客户端、属性目录、脱敏样本和控车源码**，不依赖车机管家 App，可单独复刻。

---

## 项目中文详细介绍

### 这个项目是什么

`car-adb-data` 是一套**通过普通 ADB（uid 2000 / shell）访问奇瑞 SA8295 /
SA8155 车机原厂车辆服务**的独立实现。它不需要 root、不刷分区、不安装系统
App，也不需要车机管家。

仓库包含两个部分：

| 部分 | 位置 | 能力 |
|---|---|---|
| **ADB 读取 / 数据桥** | 根目录（`src/caradb`、`dist/car-adb-bridge.jar`） | `ALL` 全量读、`GET` 单条、`SUB` 实时订阅，只读 |
| **ADB 控车** | `control/`（`control/src/adbcar`、`control/dist/adb-car-control.jar`） | `get`、`setint`、`setfloat`、空调步进、座椅记忆等，会改变车辆状态 |

### 原理

```text
adb shell (uid 2000, shell 域)
  → app_process -Djava.class.path=...jar /system/bin <MainClass>
  → ServiceManager.getService("com.mega.car.CarService")
  → mega.car.ICar（TX 1: getCarService("property")）
  → mega.car.hardware.property.ICarProperty
       TX 4: getProperty(id, area)  读取
       TX 5: setProperty(...)       写入（仅 control/）
```

原厂服务的 SELinux 规则允许 `shell` 域访问，普通 App 的 `untrusted_app`
域会被拦；所以本方法利用的是**系统原本开放给 adb shell 的权限**，不是
提权漏洞。

### 读取部分能做什么

- 全量读取：实测 3631 条属性中约 1500 条可读，耗时约 1.4 秒；
- 单条读取：按 property ID/名称读取，支持 hex/JSON/浮点/字符串；
- 实时订阅：`SUB` 注册回调，持续收到 `K`（快照）/`E`（变化）事件；
- PC 客户端：`python client/car_adb_client.py all|readable|get|sub`；
- 只用 ADB + `app_process`，桥只监听 `127.0.0.1:23999`，通过
  `adb forward tcp:23999 tcp:23999` 访问。

快速示例：

```bash
adb push dist/car-adb-bridge.jar /data/local/tmp/car-adb-bridge.jar
adb push data/vehicle_properties.json /data/local/tmp/vehicle_properties.json
adb shell "nohup app_process -Djava.class.path=/data/local/tmp/car-adb-bridge.jar \
  /system/bin caradb.CarAdbBridge 23999 /data/local/tmp/vehicle_properties.json \
  >/data/local/tmp/car_bridge.log 2>&1 &"
adb forward tcp:23999 tcp:23999
python client/car_adb_client.py all --out all.txt
```

### ADB 控车部分能做什么

控车独立放在 [`control/`](control/README.md)，它复用同一套 Binder 原理，
在 `ICarProperty` 上增加了 **TX 5 `setProperty`** 写入：

```bash
adb push control/dist/adb-car-control.jar /data/local/tmp/adb-car-control.jar

# 只读取一个属性（主驾空调原始值）
adb shell 'app_process -Djava.class.path=/data/local/tmp/adb-car-control.jar \
  /system/bin adbcar.CarPropertyCtl --get 0x0200000A --area 16'

# 写整数属性（例如左前车窗 30%，注意是 HAL 原始值）
adb shell 'app_process -Djava.class.path=/data/local/tmp/adb-car-control.jar \
  /system/bin adbcar.CarPropertyCtl --setint 0x0C000023 30'

# 空调 +0.5°C（按车型换算，内部先读后写）
adb shell 'app_process -Djava.class.path=/data/local/tmp/adb-car-control.jar \
  /system/bin adbcar.CarPropertyCtl --acstep 0.5 0 16 64'
```

也可以使用客户端：

```bash
python control/client/adb_car_control.py deploy
python control/client/adb_car_control.py get 0x0200000A --area 16
python control/client/adb_car_control.py setint 0x0C000023 30
python control/client/adb_car_control.py acstep 0.5 0 16 64
```

控车特性：

- helper 内置 **白名单 / area / 值域校验**，未知属性默认拒绝写入；
- `--setint`/`--setfloat` 写的是 HAL 原始值，不能直接按人类单位填；
- `--acstep` 接受人类摄氏度 delta，内部按车型换算；
- `--daemon-tcp <port>` 只监听 127.0.0.1，用于高频操作；
- 支持 PC Python 客户端（`control/client/adb_car_control.py`）；
- 当前只在 **SA8295 Cockpit / Android 13** 实车验证，SA8155/其他软件版本
  必须自行测试，原厂 Binder ABI 可能变。

### 安全边界（控车必须读）

- 控车是真实会改变物理部件的操作；**只在驻车、安全、自有或明确授权车辆上测试**；
- 严禁行驶中使用；严禁开放给不可信的人；
- 写之前先 `--get` 读原值，测试完恢复；
- 不要绕过 helper 的白名单/值域检查；
- 不同车型/版本可能 ABI 不兼容，错误写入可能有安全风险；
- 本仓库不包含原厂 APK、库、签名或固件；仅用于互操作研究与授权测试。

### 目录结构

```text
car-adb-data/
├── README.md                  # 读取 + 控车总览（本文件）
├── src/caradb/                # 读取桥 Java 源码
├── dist/car-adb-bridge.jar    # 读取桥构建产物
├── client/car_adb_client.py   # 读取 PC 客户端
├── data/                      # 属性目录 / 精选信号映射
├── samples/                   # 已脱敏的读取样本
├── build.ps1                  # 读取桥构建
├── control/
│   ├── README.md              # 控车原理、Binder ABI、命令/数值表
│   ├── src/adbcar/            # 控车 Java 源码
│   ├── dist/adb-car-control.jar
│   ├── client/adb_car_control.py
│   ├── build.ps1
│   ├── LICENSE                # MIT（ADB Car Control contributors）
│   └── NOTICE.md              # 控车开源协议/安全告知
├── LICENSE                    # MIT（TomatoKing-SUN，根目录）
├── NOTICE.md                  # 根目录协议告知
└── SHA256SUMS.txt
```

### 开源协议与使用要求

- **根目录读取部分**：MIT，Copyright (c) 2026 TomatoKing-SUN；
- **control/ 控车部分**：MIT，Copyright (c) 2026 ADB Car Control contributors；
- 使用、复制、修改、分发、再发布、复刻、移植、集成任一目录的代码、脚本、
  文档、目录或协议实现，须保留版权和 MIT 声明、附上 MIT 全文、不得删除
  LICENSE/NOTICE；
- 不同意上述要求请不要使用；
- 原厂服务名、接口名、商标和属性目录的权利归各自权利人。

### 版本

- 最新：**v1.2**（新增 ADB 控车 + 中文详细介绍）
  https://github.com/TomatoKing-SUN/car-adb-data/releases/tag/v1.2
- 历史：v1.1（读取桥 + 开源协议告知）
  https://github.com/TomatoKing-SUN/car-adb-data/releases/tag/v1.1
- v1.0：首次开源读取桥

---

## 0. 文件清单

```
car-adb-data/
├── README.md                          # 本文（原理 + Binder 协议 + 复刻步骤 + 踩坑）
├── control/                           # ADB 控车部分（独立 README/LICENSE/NOTICE）
├── build.ps1                          # 一键构建独立桥：javac → d8 → car-adb-bridge.jar
├── src/caradb/CarAdbBridge.java        # 独立桥源码（单文件，约 500 行，无第三方依赖）
├── dist/car-adb-bridge.jar             # 构建产物（内含 classes.dex；app_process 直接运行）
├── client/car_adb_client.py            # PC 客户端（Python 标准库）：all / readable / get / sub
├── data/vehicle_properties.json        # 原厂属性目录：3631 条，其中 readable=true 1508 条
├── data/car_signals_curated.json       # 车机管家精选信号映射（190 个 key → 属性 ID，参考）
├── SHA256SUMS.txt                     # 全部文件校验值
├── LICENSE                            # MIT License
├── NOTICE.md                          # 开源协议告知 / 使用要求
└── samples/                           # 实车输出样本（已脱敏）
    ├── bridge_ready.log                # READY port=23999 uid=2000 catalog=3631 readable=1508
    ├── all.txt                         # ALL 全量读取的输出（1500 条 K 行）
    ├── get.txt                         # GET 单条读取样本（含 hex 二进制、JSON、浮点）
    └── sub_steering.txt                # SUB 实时事件推送样本（K + E）
```

---

## 1. 结论与最快复刻（TL;DR）

**不需要 root，不需要改系统分区，不需要装 App。** 只要车机有 ADB（USB 调试或本机 TCP ADB 5555），用 `adb shell`（uid 2000）以 `app_process` 运行一个小 dex，就能直接调用原厂 `ICarProperty`，读取**全部**车辆属性（实测 1500 条可读值）并订阅实时变化。

```bash
# 0) 准备（任一方式拿到 adb；下面假设 adb 已连接车机）
# 1) 把桥和属性目录推到车机
adb push dist/car-adb-bridge.jar /data/local/tmp/car-adb-bridge.jar
adb push data/vehicle_properties.json /data/local/tmp/vehicle_properties.json

# 2) 以 shell 身份（uid 2000，免 root）启动桥
adb shell "pkill -f 'caradb.CarAdbBridg[e]' 2>/dev/null; nohup app_process \
  -Djava.class.path=/data/local/tmp/car-adb-bridge.jar /system/bin \
  caradb.CarAdbBridge 23999 /data/local/tmp/vehicle_properties.json \
  >/data/local/tmp/car_bridge.log 2>&1 &"

# 3) 端口转发（桥只监听车机 127.0.0.1:23999）
adb forward tcp:23999 tcp:23999

# 4) 读取全部属性（约 1.4 秒）
python client/car_adb_client.py all --out all.txt

# 5) 其他：单条读取 / 订阅实时变化
python client/car_adb_client.py get 0x6700037E
python client/car_adb_client.py get ID_POWER_SOC
python client/car_adb_client.py sub 0x67000322 steering_angle --seconds 10
```

实测结果：

| 操作 | 结果 |
|---|---|
| 桥进程身份 | `shell`（uid 2000），**不需要 root** |
| 属性目录 | 3631 条，其中 `readable=true` 1508 条 |
| `ALL` | **1500 条** `K ID_xxx 值`，耗时 **1.3~1.4s**（遍历 3631 条，读不到的自动跳过；多次实测 1.3~1.4s） |
| `ALL_READABLE` | **1475 条**（1508 条可读中 33 条当前车辆未实现/无值），耗时 **0.52s** |
| `GET 0x6700037E` | `V ID_POWER_BATTBASICINFO hex:0300000000000000000000000000000043010000570e000001000000` |
| `GET ID_POWER_SOC` | `V ID_POWER_SOC 30` |
| `SUB 0x67000322 steering_angle` | 立即 `K` 快照，随后持续 `E steering_angle {...}` 实时推送 |

> 车机自带本机 TCP ADB（`persist.adb.tcp.port=5555`）时，也可以在**车机内部**直接连接：  
> `nohup app_process ... &` 后 `echo ALL | nc -w 3 127.0.0.1 23999`，无需 PC 和 `adb forward`。车机管家 App 的「免 Root 车辆数据」正是走这条通道（见第 8 节）。

---

## 2. 原理与权限模型

### 2.1 原厂车辆数据链路

```
Android 应用 / app_process 进程
        │  ServiceManager.getService("com.mega.car.CarService")
        ▼
mega.car.ICar（Binder，TX 1: getCarService("property")）
        ▼
mega.car.hardware.property.ICarProperty（Binder）
        ├─ TX 4: getProperty(id, area)            → CarPropertyValue（单条读取）
        ├─ TX 1: register(callback, ids, rates)   → 订阅属性变化（回调 Binder）
        └─ TX 5: setProperty(CarPropertyValue)    → 写属性（本指南不涉及，仅列协议）
```

### 2.2 为什么 shell 可以、普通 App 不行

- 车机系统里，原厂服务 `com.mega.car.CarService` 的 SELinux 访问规则只对 **`shell` 域（uid 2000）/ `su` 域**放行；普通 App 运行在 `untrusted_app` 域，直接调用会被 SELinux/服务权限拦截（这也是为什么「车机管家」App 自身直连需要 root 或本机 ADB 通道）。
- `adb shell`（以及车机本机的 `adb connect 127.0.0.1:5555`，uid 2000）运行在 `shell` 域。
- 在 shell 进程里用 `app_process -Djava.class.path=xxx.jar /system/bin <MainClass>` 启动一个 Java 进程，这个进程的 SELinux 域仍是 `shell`，因此可以：
  1. 通过 `ServiceManager.getService("com.mega.car.CarService")` 拿到原厂 Binder；
  2. 调用 `ICarProperty` 读属性、注册回调；
  3. 把数据通过本地 TCP 端口吐给上层（PC 或同机 App）。

**实测验证（不依赖任何 App）：**

```
$ adb shell "ps -ef | grep CarAdbBridge"
shell     11777     1 ... app_process -Djava.class.path=/data/local/tmp/car-adb-bridge.jar /system/bin caradb.CarAdbBridge 23999 /data/local/tmp/vehicle_properties.json
$ adb shell "cat /data/local/tmp/car_bridge.log"
READY port=23999 uid=2000 catalog=3631 readable=1508
```

### 2.3 边界

- **根目录读取桥只读**：本指南的读取桥只做 `getProperty` 与 `register` 订阅，不做 `setProperty`。`control/` 是单独的 ADB 控车部分，按 [control/README.md](control/README.md) 使用，风险不同。
- 不写 `/system`、`/vendor`、`/boot`，不装任何系统组件；只往 `/data/local/tmp` 放一个 jar 和一个 json（可随时删除）。
- 依赖 ADB 通道保持可用（USB 调试开启，或本机 TCP ADB 5555 监听）。息屏/软件更新/重启可能让 adbd 或连接断开（可通过本机 TCP ADB 自动重连解决，见第 8.3 节）。

---

## 3. 原厂 Binder ABI（逐字段，可直接照抄复刻）

以下常量与字段顺序来自实车验证；`AIDL` 对应的描述符与事务号如下。

```
服务名          com.mega.car.CarService
ICar 描述符      mega.car.ICar
属性服务描述符   mega.car.hardware.property.ICarProperty
回调描述符      mega.car.hardware.property.ICarPropertyEventListener
```

### 3.1 获取 ICarProperty

```java
IBinder car = ServiceManager.getService("com.mega.car.CarService"); // 反射调用，见源码
Parcel data = Parcel.obtain(), reply = Parcel.obtain();
data.writeInterfaceToken("mega.car.ICar");
data.writeString("property");
boolean ok = car.transact(1 /* TX_ICAR_GET */, data, reply, 0);
reply.readException();
IBinder prop = reply.readStrongBinder();   // ICarProperty
```

> `android.os.ServiceManager` 是隐藏类，在 app_process 里用反射 `Class.forName("android.os.ServiceManager").getMethod("getService", String.class)` 调用即可（普通 App 受隐藏 API 限制，shell 域/app_process 不受限）。

### 3.2 读一条属性（TX 4）

请求：

```
writeInterfaceToken("mega.car.hardware.property.ICarProperty")
writeInt(propertyId)        // 例如 0x6700037E（十进制 1728054142）
writeInt(area)              // 0 = 全局/无分区（目录内属性基本都用 0；空调分区属性另有 area，见 3.5）
transact(4, data, reply, 0)
```

应答（`reply`）：

```
readException()
int present      // 0 = CarPropertyValue 为 null（无此属性/未实现）
int id           // 回显属性 ID
int area         // 回显 area
int status       // 0 = STATUS_AVAILABLE；非 0 = 不可用/默认值（本实现直接当无值处理）
long timestamp   // 毫秒时间戳
String typeClass // 值的类型类名：java.lang.String / [B / java.lang.Integer / java.lang.Float / ...
<value>          // 见下
```

值编码（关键，容易踩坑）：

| typeClass | 值编码 |
|---|---|
| `java.lang.String` | **不是 `readValue`**，而是 `readBlob()` 取 UTF-8 字节数组（原厂 `CarPropertyValue.writeToParcel` 对 String 走 blob）；很多属性返回 JSON 字符串（如 `ID_RAWDUMP_RESPONSE`、`ID_STEERING_ANGLE_ANDROID`） |
| `[B`（byte[]） | `readBlob()`；如 `ID_POWER_BATTBASICINFO` 返回 20 字节二进制 |
| 其他（int/long/float/double/boolean/数组/Serializable） | `readValue(CarAdbBridge.class.getClassLoader())` |

### 3.3 注册属性监听（TX 1）

请求：

```
writeInterfaceToken("mega.car.hardware.property.ICarProperty")
writeStrongBinder(callback)     // 自定义 Binder，强引用保存，防止被 GC 回收
writeIntArray(ids)              // 要订阅的属性 ID 数组
writeFloatArray(rates)          // 对应采样率（Hz），建议 1~10；本实现默认 1.0
transact(1, data, reply, 0)
```

提示：
- 每个新属性建议用**独立 Binder 回调**（原厂实现中同一 Binder 重复注册可能覆盖之前注册；车机管家即为每个动态订阅新建 Binder 并保存强引用）。
- 车机管家基础通道一次注册 136 个精选 ID（分两批：基础 + 可选能源），动态 `SUB` 每个属性单独注册；实测每进程 64 个动态订阅没问题。
- 订阅过量/高频会占用总线与回调线程，按需订阅即可。

回调 `Binder.onTransact(int code, Parcel data, Parcel reply, int flags)`：

```
code == 1
data.enforceInterface("mega.car.hardware.property.ICarPropertyEventListener")
int count = data.readInt()
循环 count 次：
  int present = data.readInt(); if (present == 0) continue;
  data.readInt();            // eventType
  data.readString();         // CarPropertyValue 类名
  int id = data.readInt();
  int area = data.readInt();
  int status = data.readInt();   // 0 = available
  data.readLong();               // timestamp
  String cls = data.readString();
  <value>：与 3.2 相同（String→readBlob；[B→readBlob；其他→readValue）
  data.readInt();                // relative
  data.readValue(loader);        // extension（可忽略）
reply.writeNoException();  // 若 reply != null
return true;
```

- 事件回调运行在 Binder 线程；处理要快，写 socket 时加锁同步。
- `status != 0` 或 value 为 null 时不要当成 0/旧值（原厂会发不可用占位）；本实现输出 `X <key> unavailable`。

### 3.4 写属性（TX 5，仅列协议，本指南不实现）

```
writeInterfaceToken(PROP_DESC)
writeInt(1)                // CarPropertyValue != null
writeInt(id); writeInt(area); writeInt(0 /*status*/); writeLong(now)
writeString(typeClass)     // 例如 "java.lang.Integer" / "java.lang.Float" / "java.lang.String"
<value>                    // String 同样用 writeBlob(UTF-8)；int/float 用 writeValue
writeInt(0)                // relative
writeValue(null)           // extension
transact(5, data, reply, 0)
```

写属性属于控制类操作，权限/安全风险更高，本指南不做；请只在明确需求与合法范围内使用。

### 3.5 area 说明

- 目录中绝大多数属性用 `area = 0` 即可读到值（车机管家把这套目录当"扁平目录"，全部用 area 0）。
- 少数分区属性需要指定 area：例如空调温度设定 `AC_SETPOINT` 按座位分区（主驾 16、副驾 64、后排 128 等），车机管家用 `CarSignalCatalog.AcZone` 处理；`GET`/`ALL` 默认 area=0 读不到时，不代表属性不存在。需要时按原厂定义传对应 area（`ICarProperty.getProperty(id, area)` 同一接口，area 就是第二个参数）。

---

## 4. 属性目录（"全部数据"的范围）

### 4.1 文件与结构

`data/vehicle_properties.json`（395KB，来源：车机管家 0.6.76 内置目录，实车验证可用）：

```json
{
  "version": 1,
  "note": "...",
  "count": 3631,
  "readable": 1508,
  "properties": [
    {"id": 268435458, "name": "ID_ACCOUNT_FACE_ID", "domain": "Account", "topic": "Account/AccountFaceId", "readable": false},
    {"id": 1728054142, "name": "ID_POWER_BATTBASICINFO", "domain": "Signal", "topic": "", "readable": true}
  ]
}
```

- `id`：属性 ID（十进制；源码里常用十六进制，如 `0x6700037E` = 1728054142）。
- `name`：原厂属性名（`ID_...`），**同一 name 可能对应多个 ID**（例如 `ID_POWER_STATUS` 有 `0x50000016` 和 `0x670000b8`）——用 ID 区分，或同时核对值。
- `domain`：原厂域（Ecu / Signal / Climate / Driving / Lighting / VehicleBody / ElecPower / ...）。
- `topic`：原厂信号路径（可读属性中 Ecu/Signal 域大部分为空，以 `ID_` 命名为准）。
- `readable`：目录标注是否可读；实测 `readable=true` 的 1508 条里约 1475 条能读到值，`ALL` 遍历全部 3631 条得到 1500 条值（有少量标注不可读但实际可读）。

**域分布（readable=true，共 1508 条）**：Ecu 948、Signal 405、SequoiaAvm 27、SequoiaCarAudio 19、Comforts 16、ElecPower 14、Climate 12、Sequoia 12、Driving 11、Lighting 10、VehicleBody 9、EntryLocks 4、Warnings 4、Windows 4、Adas 3、RedwoodCustomKey 3、Settings 3、VehicleMotion 3、Apa 1。

### 4.2 目录从哪来 / 怎么复刻

- 目录内容来自原厂定义（车机各车型的车辆属性清单）。车机管家从原厂设置类 APK 的属性定义整理出该 JSON 并随 APK 分发（车机内部保存为 `assets/resources/vehicle_properties.json`）。
- **复刻时的正确做法**：先以实车 `ALL` 的输出为准（实测 1500 条可读值就是当前车辆真实可用的全集）；`data/vehicle_properties.json` 用作属性名、域和 ID 的对照表。不同车型/软件版本目录会有差异（多/少若干属性），不要把 1508 当成固定值。
- 若想自己枚举：`ALL` 已经遍历了目录全部条目；也可以把 `ALL` 结果按 `ID_...` 名称重新建表，然后用 `GET <name|0xID>` 验证个别属性。

### 4.3 车机管家精选信号（190 个 key → ID）

`data/car_signals_curated.json`：车机管家 `CarSignalCatalog` 的 190 个精选 key（`speed`、`gear`、`turn_left`、`turn_right`、`hv_soc`、`tire_kpa_fl`…）与属性 ID 的映射（含标签、推荐采样率）。其中 4 个（`discharge_pwr_reev`、`charge_gun_ac`、`gun_elock`、`cdu_mode`）不在目录 JSON 中但实车可读（0x670002BB / 0x67000006 / 0x67000033 / 0x67000032）。
这是 App 的"常用信号"子集；**独立读取全部数据不需要它**，但复刻 App 语义时很有用。

---

## 5. 独立参考实现（本仓库 `CarAdbBridge`）

### 5.1 设计

- 单文件 Java（`src/caradb/CarAdbBridge.java`），只依赖 Android framework（`android.os.*`、`org.json`），不依赖车机管家任何代码。
- 启动：`app_process -Djava.class.path=car-adb-bridge.jar /system/bin caradb.CarAdbBridge <port> [catalog.json]`
- 监听 `127.0.0.1:<port>`，行协议；**多个客户端可轮流连接**（断开后服务继续运行）。
- 根目录读取桥只读；支持 `ALL` / `ALL_READABLE` / `GET` / `SUB` / `UNSUB` / `PING`。控车见 `control/`。

### 5.2 构建

需要 JDK 17、Android SDK `android.jar`、`d8.jar`（Android build-tools）。本仓库 `build.ps1` 已封装（Windows；Linux 可用等价命令）：

```powershell
.\build.ps1
# 产物：dist/car-adb-bridge.jar
```

等价手工命令：

```bash
javac -encoding UTF-8 -source 8 -target 8 -classpath android.jar -d build/classes src/caradb/CarAdbBridge.java
jar --create --file build/classes.jar -C build/classes .
java -cp d8.jar com.android.tools.r8.D8 --lib android.jar --min-api 28 --output build/dex build/classes.jar
jar --create --file dist/car-adb-bridge.jar -C build/dex classes.dex
```

> 关键：`app_process -Djava.class.path=...` 的 classpath 必须是含 `classes.dex` 的 jar/apk（ART 运行 dex，不是 `.class` 字节码）。直接把 javac 的 class jar 交给 d8，再把产出的 `classes.dex` 打成 jar 即可。

### 5.3 部署与运行（PC adb）

```bash
adb push dist/car-adb-bridge.jar /data/local/tmp/
adb push data/vehicle_properties.json /data/local/tmp/
adb shell "pkill -f 'caradb.CarAdbBridg[e]' 2>/dev/null; nohup app_process \
  -Djava.class.path=/data/local/tmp/car-adb-bridge.jar /system/bin \
  caradb.CarAdbBridge 23999 /data/local/tmp/vehicle_properties.json \
  >/data/local/tmp/car_bridge.log 2>&1 &"
sleep 2
adb shell "cat /data/local/tmp/car_bridge.log"     # READY port=23999 uid=2000 catalog=3631 readable=1508
adb forward tcp:23999 tcp:23999
```

> `pkill -f` 的匹配串用 `CarAdbBridg[e]`（正则字符类）：避免 pkill 匹配到正在执行该命令的 shell 自身。若把 `pkill` 和启动写在同一行 shell 命令里，用这个写法才安全。

### 5.4 车机内直接运行（不经过 PC / 无需 adb forward）

车机已开本机 TCP ADB（`persist.adb.tcp.port=5555`，`[::]:5555 LISTEN`；车机管家「本机 TCP ADB」页可连接授权，uid 2000）：

```bash
# 在车机 shell（adb shell 或本机 ADB 终端）中：
nohup app_process -Djava.class.path=/data/local/tmp/car-adb-bridge.jar /system/bin \
  caradb.CarAdbBridge 23999 /data/local/tmp/vehicle_properties.json >/data/local/tmp/car_bridge.log 2>&1 &
echo ALL | nc -w 3 127.0.0.1 23999 | grep -c '^K '      # 实测 1500
```

App 内集成时就是用本机 TCP ADB 的 shell（`LocalAdbBackend`）启动同一个桥，再连 `127.0.0.1:<port>`（第 8 节）。

### 5.5 TCP 行协议（UTF-8，每行一条）

| 命令（客户端→桥） | 响应（桥→客户端） |
|---|---|
| `ALL` | `ALLSTART` → `K <属性名> <值>` ×N → `END`（遍历目录全部 3631 条，有值的才输出，实测 1500 条 / 约 1.4s） |
| `ALL_READABLE` | 同上，仅 `readable=true` 的 1508 条（实测 1475 条 / 0.52s） |
| `GET <spec>` | `V <属性名> <值>` 或 `V <属性名> NULL`；`spec` 可为 `0x` 十六进制 ID、十进制 ID、属性名（如 `ID_POWER_SOC`） |
| `SUB <spec> <key> [rate]` | 先立即回 `K <key> <值>`（或 `X <key> unavailable`），之后属性变化推 `E <key> <值>`；`rate` 1~10Hz（默认 1.0） |
| `UNSUB <key>` | `OK unsub <key>`（停止该 key 输出；Binder 订阅保留到进程退出） |
| `PING` | `PONG` |
| 其他 | `ERR ...` |

值格式：普通数值/字符串直接文本；JSON 字符串原样输出（单行）；二进制为 `hex:<小写十六进制>`（>128 字节为 `bytes:<长度>`）；`X <key> unavailable` 表示该属性当前不可用。

### 5.6 客户端

```bash
python client/car_adb_client.py all --out all.txt       # 全部属性
python client/car_adb_client.py readable                # 仅 readable
python client/car_adb_client.py get 0x6700037E
python client/car_adb_client.py get ID_POWER_SOC
python client/car_adb_client.py sub 0x67000322 steering_angle --seconds 10
```

客户端只用 Python 标准库；`--host/--port` 可改（默认 `127.0.0.1:23999`；车机内运行可连本机）。

### 5.7 性能与限制

- 实测（SA8295）：`ALL` 1500 条/约 1.4s；`ALL_READABLE` 1475 条/0.52s；单条 `GET` < 5ms；`SUB` 事件延迟约 20~300ms（转向角实测）。
- 桥是单线程服务：同一时刻只服务一个客户端（一个客户端连接期间其他连接排队）；客户端断开后自动接收下一个连接。
- 桥进程常驻；需要停掉时：`pkill -f 'caradb.CarAdbBridg[e]'`。
- 属性读取失败（返回 null / status≠0）时静默跳过，不阻塞整体。
- 内存/CPU：常驻约 1 个 app_process 进程；`ALL` 时短时 CPU 峰值。

---

## 6. 实测样本

`README` 同目录 `samples/`：

**桥就绪**（`bridge_ready.log`）：
```
READY port=23999 uid=2000 catalog=3631 readable=1508
```

**单条读取**（`get.txt`）：
```
V ID_POWER_BATTBASICINFO hex:0300000000000000000000000000000043010000570e000001000000
V ID_POWER_SOC 30
V ID_STEERING_ANGLE_ANDROID {"extension":null,"relative":false,"time":1797653485532,"valid":true,"value":{"SteeringAngle":32743,"SteeringAngleVD":0}}
V ID_TIRE_KPA_NUM_LEFTFRONT 258.124
```

**全部读取**（`all.txt`，1500 条；节选）：
```
K ID_ADAS_BSD_CONFIG 2
K ID_RAWDUMP_RESPONSE {"id":"raw_dump_get","ack":"enable_mini_rawdump\n","status":"true"}
K ID_AIR_CD_AC_MODE 1
K ID_IN_CABIN_PM25_DENSITY 0.0
K ID_POWER_SOC 30
K ID_POWER_BATTBASICINFO hex:0300000000000000000000000000000043010000570e000001000000
K ID_RANGE_AVAL_CLTC 47
K ID_RANGE_AVAL_DYNAMIC 25
K ID_RANGE_AVAL_WLTC 35
K ID_TIRE_KPA_NUM_LEFTFRONT 258.124
K ID_TRIP_ACERAGE_SPEED_B 42.515022
...
```

**实时订阅**（`sub_steering.txt`）：
```
K steering_angle {"extension":null,"relative":false,"time":1797653475363,"valid":true,"value":{"SteeringAngle":32743,"SteeringAngleVD":0}}
E steering_angle {"extension":null,"relative":false,"time":1797653476189,"valid":true,"value":{"SteeringAngle":32742,"SteeringAngleVD":0}}
E steering_angle {"extension":null,"relative":false,"time":1797653476211,"valid":true,"value":{"SteeringAngle":32743,"SteeringAngleVD":0}}
...
```

---

## 7. 数据解码参考

- 原厂值多为**原始工程值**，需要按语义换算：
  - `ID_POWER_SOC 30` → SOC 30%（注意部分信号是 0.5% 步长或 0.1 单位，以车机仪表显示核对）；
  - `ID_TIRE_KPA_NUM_LEFTFRONT 258.124` → 胎压原始值（车机管家按 `258.124/100 ≈ 2.58 bar` 或按 kPa 显示，以原厂定义为准）；
  - `ID_SENSOR_INSIDE_TEMP`（如 `inside_temp 225`）→ 0.1℃ 单位（22.5℃）；
  - `ID_DRV_INFO_SPEED_INFO 0.0` → km/h；`ID_DRV_INFO_GEAR_POSITION 4` → P/R/N/D 枚举（4=D 在实测车辆上；需对照原厂枚举，车机管家 `gearLetter` 有映射）；
  - 二进制：`ID_POWER_BATTBASICINFO` 20 字节（`hex:`），需按原厂结构体解码（车机管家 `VehicleTelemetryPolicy` 有电池基础信息解码逻辑）；
  - JSON：`ID_STEERING_ANGLE_ANDROID`（`value.SteeringAngle` 为原始角度，`32743` 附近为回正）、`ID_..._SUSP` 等，字段随原厂定义。
- 车机管家 `CarSignalCatalog`（`data/car_signals_curated.json`）+ `VehicleTelemetryPolicy` 里已有 190 个精选信号的键名、单位和展示逻辑，可作为解码参考；**全部数据**请以 `ALL` 的原始值为准，按需选择。
- 建议：先 `ALL` 保存一次基线，找出关心属性的 `ID_...`，再用 `SUB` 只订阅这些 ID，避免全量高频。

---

## 8. 在 App 中复刻（车机管家 0.6.76–0.6.78 的做法，供参考）

车机管家把上述"桥"内置在 APK 中（`cn.car.manager.CarSignalBridge`，协议与独立版基本一致：初始 `K` 快照 + `BASE` + `E` 事件 + `ALL` + `SUB` + `PICK` 等），并在 App 侧做数据源管理：

### 8.1 两条读取通道

| 通道 | 启动方式 | 适用 |
|---|---|---|
| Root | App 取得 root（8295 用 DFRoot 自建 rootd）→ `RootShell.startDirectBridge("/system/bin/app_process ... CarSignalBridge 23888")` | Android 13（8295）默认 |
| 本机 TCP ADB | App 连接车机本机 ADB `127.0.0.1:5555`（uid 2000，`LocalAdbManager`/`LocalAdbBackend`）→ `launchDetachedBridge("app_process ... CarSignalBridge 23888")` | Android 11（8155）默认；Android 13 手动切换/无 root 回退 |

- 两条通道启动的是**同一个桥**，输出同一套 `K`/`E` 信号，因此上层（车辆实时数据、自动化触发、盲区影像、氛围灯联动、投屏等）不需要区分数据来源。
- 安全约束：`RootGuard` 白名单允许 `app_process ... CarSignalBridge <port>`（仅限本 App 自带桥类 + 合法 APK 路径 + 端口）；`AdbProtocol.executeDetachedBridge` 只允许后台启动自带桥守护进程。

### 8.2 自动 + 手动切换

- 设置项 `telemetry_source`：`auto`（默认）/ `root` / `adb`。
- 自动规则：`Build.VERSION.SDK_INT == 30`（Android 11）→ 本机 ADB；`== 33`（Android 13）→ Root；其他版本 root 可用则 Root，否则本机 ADB。
- 自动模式可用性回退：自动选中的通道不可用而另一条可用时自动回退（手动选择则严格按选择）。
- 手动切换：车辆实时数据页右上角（布局选项左侧）开关，固定文案「本机ADB / ROOT」；切回与系统自动一致的来源时恢复"自动"。同时「••• → 数据源」提供"自动 / ROOT 读取 / 本机 ADB 读取"三选一。
- 切换时 `CarSignals.restart()`：**保留所有已注册监听者**（自动化触发器、盲区影像、投屏、氛围灯联动、引擎声等），只重建桥进程与 socket，并发送一次 `signals_invalidated` 让监听者清理旧基线；否则切换后只有页面自己还能收到数据，其他模块会全部"失联"（这是实现时最容易踩的坑）。
- 无 root 连接本机 ADB 后 `CarSignals.pokeNow()` 立即唤醒等待中的信号线程（否则要等 6 秒轮询）。

### 8.3 息屏/更新后的 ADB 掉线恢复

- 车机 `persist.adb.tcp.port=5555` 使本机 TCP ADB 在重启后仍监听；App 侧在**每次回到主页**时检测状态并尝试连接一次（`MainActivity.checkTcpAdbOnHome()` → `LocalAdbManager.connect(port)`；`canStartInitialConnection()` 原本只在冷启动时自动连一次，若需"每次回主页都重连一次"可在该处去掉该限制并加一个默认开启的设置开关）。
- 桥与 socket 断开后信号线程按 3s→6s→12s→20s 退避重连；另一条通道可用时自动回退。
- Root 通道在 root 会话失效（KernelSU 会话被杀/授权撤销/提权被关闭）时同样会退避重连或回退 ADB。

### 8.4 App 侧消费（都是同一份 `CarSignals` 快照/事件）

- `CarSignals.snapshot()` / `value(key)` / `addListener(...)`：快照 `K` / 事件 `E` / `BASE` 统一缓存；
- 自动化触发器（`AutomationSignals` → `CarTriggerLogic`）：`car_door`/`car_gear`/`car_light`/`car_lock`/`car_power`/`car_charge` 等车况触发、`car_property` 动态属性触发（`SUB <id> <key> 1.0`）、以及**内置语音提醒**（转向灯/车门/挡位/车锁等 → 播放音频）都来自 `CarSignals`；切换数据源/无 root 时只要 `CarSignals` 就绪即可正常触发；
- 盲区影像（`ClusterBlindSpotCast`）：监听 `turn_left`/`turn_right`/`gear`/`steering_angle` 事件 → 主屏悬浮窗 / 仪表盲区投屏；
- 仪表投屏（`ClusterDisplayCast`）、氛围灯联动（`MusicRhythmService`）、模拟声浪（`EngineSoundService`）等同理。

### 8.5 版本记录（本次相关）

- 0.6.77：新增数据源自动/手动切换（Android 11→本机 ADB、Android 13→Root），车辆实时数据页新增开关；`CarSignals` 支持本机 TCP ADB 启动桥。
- 0.6.78：切换数据源时保留监听者（修复切换后自动化/盲区/语音等不读 ADB 数据的问题）；固定开关文案；本机 ADB 连接后立即唤醒信号桥。

---

## 9. 复刻踩坑清单

1. **必须 shell 域**：普通 App 里直接调用 `com.mega.car.CarService` 会失败；用 `adb shell app_process`（或 App 的 `127.0.0.1:5555` 本机 ADB）才能访问。
2. **`app_process` 的 classpath 是 dex**：`-Djava.class.path=` 指向含 `classes.dex` 的 jar/apk（不是 `.class` 的 jar）。用 d8 生成 dex 再打 jar。
3. **服务名/描述符/事务号/字段顺序**必须与第 3 节一致；`String` 值用 `readBlob`（不是 `readValue`），写 String 用 `writeBlob`。
4. **`writeInterfaceToken` 不能省**；每个 Binder 事务独立 `Parcel.obtain()`/`recycle()`，注意异常时的回收。
5. **回调 Binder 要强引用**（静态/List 保存），否则被 GC 后收不到事件；每个新属性用独立 Binder 回调；rate 1~10Hz；订阅前先 `GET` 一次建立初值。
6. **`status != 0` 不是 0**：不可用/默认占位要跳过或标记 `unavailable`，不能让上层误以为值变成 0。
7. **同名不同 ID**：`ID_POWER_STATUS` 等重复名要按 ID 区分（`ALL` 输出会重复 name，建议同时记录 ID 或用 `SUB` 自定义 key）。
8. **`ALL` 遍历全部 3631 条**：有的属性读不到/慢/不可用，整体耗时约 1.4s；频繁轮询 `ALL` 不如 `SUB` 需要的 ID。
9. **目录随版本变**：0.6.76 目录 3631/1508；不同车型/版本会增减；以实车 `ALL` 为准，不要硬编码数量。
10. **进程/端口管理**：`pkill -f 'caradb.CarAdbBridg[e]'`（方括号避免自杀）；桥常驻，端口别与车机管家（23888）或其投屏桥冲突；重启/更新后可能需重新拉起。
11. **ADB 掉线**：息屏、软件更新、adbd 重启会断；用本机 TCP ADB（`persist.adb.tcp.port=5555`）+ 自动重连/回主页重连；`adb forward` 在 adb server 重启后会失效，需要重新 forward。
12. **别在 `onTransact`/回调线程里做重活**（写盘、复杂解析）；回调里只做映射+发送。
13. **根目录读取桥只读**：不要在本读取桥里写属性/改系统分区；控车能力仅在 `control/`，按其安全规则使用。

---

## 10. 合规与安全声明

- 本指南用于**自有车辆**的车辆数据读取、研究与开源学习；`com.mega.car.CarService` / `ICarProperty` 是车机原厂非公开接口，**可能随 OTA/车型变化**，不保证跨车型/跨版本兼容。
- 根目录读取操作只读、不改变车辆状态；`control/` 控车会改变物理状态，必须驻车/授权使用；请勿将本方法用于未授权车辆或规避安全机制。
- 不开源/分发原厂私有组件（APK、库、签名等）；本仓库只包含自写的参考实现、属性名/ID 目录与协议说明。属性目录来自车型公开可见的车辆信号定义整理，仅作互操作说明；如权利方有异议请删除。
- 使用风险自负；涉及行车安全的数据请仅作参考，不要替代仪表显示或安全判断。

---

## 11. 附录：实测环境、验证记录与参考

- 设备：SA8295 Cockpit（`ro.product.name=rocky`，Android 13，API 33，kernel 5.15.149），ADB `<serial>`。
- 验证日期：2026-12-19。
- 桥进程：`shell`（uid 2000），`READY port=23999 uid=2000 catalog=3631 readable=1508`。
- `ALL`：1500 条 / 1.3~1.4s；`ALL_READABLE`：1475 条 / 0.52s；`GET`、`SUB` 样本见 `samples/`。
- 车机管家 0.6.76/0.6.78 中对应实现参考文件：
  `CarSignalBridge.java`、`CarPropertyHelper.java`、`CarSignalCatalog.java`、`CarPropertyCatalog.java`、`CarSignals.java`、`LocalAdbBackend.java`、`LocalAdbManager.java`、`RootGuard.java`、`AdbProtocol.java`、`EtControls.java`、`AppSettingsPage.java`、`MainActivity.java`。

---

*协议字段与命令均来自实车抓包/源码交叉验证；若你的车机版本字段有差异，以 `GET`/`ALL` 实际返回为准，按第 3 节逐字段核对即可。*

---

## 12. License

根目录读取/数据桥部分采用 **MIT License**（Copyright (c) 2026 TomatoKing-SUN），见 [LICENSE](LICENSE)；使用要求见 [NOTICE.md](NOTICE.md)。`control/` 控车部分采用 **MIT License**（Copyright (c) 2026 ADB Car Control contributors），见 [control/LICENSE](control/LICENSE) 与 [control/NOTICE.md](control/NOTICE.md)。

- 原厂服务名、Binder 描述符、属性名/ID 等仅用于互操作说明；相关商标/接口权利归原厂所有；
- 第三方组件、原厂 APK/库/签名不在本仓库；
- 实测样本已对 VIN、SN、UUID、licenseId 等车辆标识做脱敏；
- 使用风险自负，仅用于自有/授权车辆。




