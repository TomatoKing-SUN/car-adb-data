# 通过 ADB（免 Root）控制奇瑞 SA8295 车机车辆属性 — 独立复现指南

> [!IMPORTANT]
> **开源协议告知 / 安全警告**
> 本目录的代码、文档、脚本、客户端和协议说明按 **MIT License** 发布，
> 版权归 **ADB Car Control contributors**。任何使用、复制、修改、分发、
> 再发布、复刻、移植、集成相关代码、脚本或实现方法的，均须遵守
> [LICENSE](LICENSE) 与 [NOTICE.md](NOTICE.md)：保留版权与许可声明、
> 附上 MIT 全文、不得删除或规避许可信息。不同意请不要使用。
> **本工具会改变车窗、空调、座椅、尾门等物理状态；只允许在驻车、安全、
> 自有/授权车辆上测试，严禁行驶中使用。**

> 适用：奇瑞 SA8295 Cockpit（Android 13 / `ro.product.name=rocky`）实测。
> 本仓库**不依赖车机管家或任何预装 App**：只要 ADB 能连上车机，`adb shell`（uid 2000，shell）就能直接调用原厂车辆服务。
> 附带可直接运行的独立 dex（`dist/adb-car-control.jar`）、Java 源码、构建脚本和 Python 客户端；零第三方依赖。

> ⚠️ **安全第一**：下面是可以真正改变车窗、空调、座椅、尾门、儿童锁等物理部件的车控指令。**只在车辆驻车、安全的环境下、对自己的车测试**；不要边开车边试验，不要开放给不可信的人。测试完把改动恢复到原值。**继续前请确认你理解每条命令的作用。**

---

## 0. 文件清单

```
开源-ADB控车/
├── README.md                          # 本文：原理 + Binder ABI + 命令/数值表 + 复刻步骤
├── LICENSE                            # MIT
├── NOTICE.md                          # 开源协议/安全告知
├── build.ps1                          # Windows 一键构建：javac → d8 → jar(classes.dex)
├── src/adbcar/CarPropertyCtl.java     # 独立实现（单文件，零项目依赖）
├── dist/adb-car-control.jar           # 构建产物：内含 classes.dex，用 app_process 在车机运行
├── client/adb_car_control.py          # 可选 PC 客户端（Python 标准库）
└── SHA256SUMS.txt                     # 文件校验值
```

`adb-car-control.jar` 不是给电脑 JVM 用的普通 jar，里面是 Android 的 `classes.dex`；它在**车机上**由 `app_process` 运行。

---

## 1. TL;DR — 最快复现

前提：`adb devices` 能看到车机，`adb shell id` 显示 `uid=2000(shell)`（不需要 root）。

### 方式 A：原厂自带的 `cmd` 测试入口（无需推任何文件）

这台车的 `com.mega.car.CarService` 注册了 `cmd` 子命令，shell 身份可以直接调用。2026-12-20 实车验证过：

```bash
adb shell cmd com.mega.car.CarService get 0x0200000A 0x10
adb shell cmd com.mega.car.CarService set 0x0200000A 0x10 17.0
```

- 参数：`get <属性ID> [area]` / `set <属性ID> [area] <值>`（示例中的 area 用十六进制 `0x10`=16；具体以你车机上 `adb shell cmd com.mega.car.CarService` 的帮助为准）。
- `cmd set` 写的是 **HAL 原始值**：这台非 REEV（`ro.vendor.build.vehicle_model=E0X`）车机空调温度原始值 = `(℃ − 15.5) × 2`，所以 **24℃ → 写 17.0，不是 24.0**。
- 只适合少量简单 get/set；没有 area 校验、白名单、float/string 辅助等，做复杂操作建议用方式 B。

### 方式 B：推一个独立 jar，用 `app_process`（推荐，本仓库提供）

```bash
# 1) 推到车机（普通 /data/local/tmp 即可，不装 APK、不动系统分区）
adb push dist/adb-car-control.jar /data/local/tmp/

# 2) 读取（示例：主驾空调温度 area=16）
adb shell 'app_process -Djava.class.path=/data/local/tmp/adb-car-control.jar /system/bin adbcar.CarPropertyCtl --get 0x0200000A --area 16'

# 3) 写入（示例：左前车窗 30%；数值是 HAL 编码，先看第 4、5 节）
adb shell 'app_process -Djava.class.path=/data/local/tmp/adb-car-control.jar /system/bin adbcar.CarPropertyCtl --setint 0x0C000023 30'

# 4) 空调 +0.5℃（会先读主驾当前原始值，算目标后写 16/64 两个温区，推荐用它而不是手算）
adb shell 'app_process -Djava.class.path=/data/local/tmp/adb-car-control.jar /system/bin adbcar.CarPropertyCtl --acstep 0.5 0 16 64'
```

也可以直接用 Python 客户端（自动拼好上面那段长命令；`--serial` 可选）：

```bash
python client/adb_car_control.py deploy
python client/adb_car_control.py get 0x0200000A --area 16
python client/adb_car_control.py setint 0x0C000023 30
python client/adb_car_control.py setfloat 0x0200000A 17.0 --area 16
python client/adb_car_control.py acstep 0.5 0 16 64
python client/adb_car_control.py seatmem 1 16
```

> 所有 `--set*` 默认都会被 helper 的白名单校验（属性 ID、area、值域）；不在白名单会输出 `denied ...`，不会写入。
> `--setint` 和 `--setfloat` 写入的是 **HAL 层原始值**；只有 `--acstep` 的 `delta` 是人用摄氏度（它内部按车型换算）。

---

## 2. 原理与权限模型

### 2.1 调用链

```
adb shell (uid 2000, shell) / app_process
        │  ServiceManager.getService("com.mega.car.CarService")
        ▼
mega.car.ICar (Binder) ── TX 1: getCarService("property")
        ▼
mega.car.hardware.property.ICarProperty
        ├─ TX 4: getProperty(id, area)            → CarPropertyValue（读取）
        └─ TX 5: setProperty(CarPropertyValue)    → 写（改变车辆状态）
```

### 2.2 为什么普通 App 不行，ADB shell 可以

- 原厂 `com.mega.car.CarService` 的 SELinux 规则允许 **`shell` 域（uid 2000）/ `su` 域（uid 0）** 访问。
- 普通 App 运行在 `untrusted_app` 域，直接调用会被 SELinux/服务权限拦截。
- `adb shell` 启动的 `app_process` 进程仍在 `shell` 域，因此**不需要 root、不需要改系统分区、不需要安装 App**。
- 实测：`adb shell id` → `uid=2000(shell)`，上述进程以 uid 2000 成功完成读写。

### 2.3 适用范围 / 边界

- 只在 **奇瑞 SA8295 Cockpit / Android 13** 上实测（`ro.product.name=rocky`，kernel 5.15.149，user build）。SA8155 或不同车机软件版本可能不同，请自行验证。
- 这是原厂内部 Binder 接口，不是官方公开 SDK。**换软件版本可能改 ABI 或收紧权限**。
- 本文只整理**普通 ADB 调试授权后**的能力；不涉及绕过权限、提取密钥或修改系统。
- 无 root 时每条命令要冷启动一次 `app_process`，大约 **1–3 秒**；高频操作可用 `--daemon-tcp <port>`（只监听车机回环 127.0.0.1，见第 4.4 节）。
- 依赖 ADB 一直在线；如果断开重连，ADB 授权保持（因系统而异），重连后直接重新执行即可。

---

## 3. 原厂 Binder ABI（逐字段，可照着复刻）

常量：

```java
String CAR_SERVICE_NAME = "com.mega.car.CarService";
String ICAR_DESCRIPTOR = "mega.car.ICar";
String PROPERTY_KEY = "property";
String ICAR_PROPERTY_DESCRIPTOR = "mega.car.hardware.property.ICarProperty";
int TX_ICAR_GET_CAR_SERVICE = 1;
int TX_ICARPROP_GET_PROPERTY = 4;
int TX_ICARPROP_SET_PROPERTY = 5;
```

### 3.1 拿到 `ICarProperty`

通过反射调 `android.os.ServiceManager`（`getService` 失败可试 `checkService`）：

```java
Class<?> sm = Class.forName("android.os.ServiceManager");
IBinder car = (IBinder) sm.getMethod("getService", String.class)
    .invoke(null, CAR_SERVICE_NAME);

Parcel data = Parcel.obtain(), reply = Parcel.obtain();
data.writeInterfaceToken(ICAR_DESCRIPTOR);  // "mega.car.ICar"
data.writeString("property");
boolean ok = car.transact(1, data, reply, 0); // TX1: getCarService(String)
reply.readException();
IBinder prop = reply.readStrongBinder();      // ICarProperty
```

### 3.2 读取一条属性（TX 4）

```java
data.writeInterfaceToken(ICAR_PROPERTY_DESCRIPTOR);
data.writeInt(propId);   // 例 0x0200000A
data.writeInt(area);     // 默认 0；空调主驾=16 副驾=64 后排=1792；座椅主驾=16 副驾=64...
prop.transact(4, data, reply, 0);
reply.readException();
if (reply.readInt() == 0) return null; // null CarPropertyValue
reply.readInt();    // id
reply.readInt();    // area
reply.readInt();    // status
reply.readLong();   // timestamp
String type = reply.readString();  // "java.lang.Integer" / "java.lang.Float" / "java.lang.String" / "[B" ...
if ("java.lang.String".equals(type)) {
    byte[] blob = reply.readBlob(); // 字符串在 MegaParcel 里是 UTF-8 blob
} else if ("[B".equals(type)) {
    byte[] blob = reply.readBlob();
} else {
    Object val = reply.readValue(CarPropertyCtl.class.getClassLoader());
}
```

helper 打印时用 `String.valueOf(val).trim()`。返回 `value=null` 表示该属性当前无值/未实现。

### 3.3 写一条属性（TX 5）— 整数和浮点

```java
data.writeInterfaceToken(ICAR_PROPERTY_DESCRIPTOR);
data.writeInt(1);                 // CarPropertyValue != null
data.writeInt(propId);
data.writeInt(area);
data.writeInt(0);                 // status
data.writeLong(SystemClock.uptimeMillis());
data.writeString("java.lang.Integer"); // 或 "java.lang.Float"
data.writeValue(Integer.valueOf(v));   // Float 用 Float.valueOf(v)
data.writeInt(0);                 // relative
data.writeValue(null);            // extension
prop.transact(5, data, reply, 0);
reply.readException();
```

**字符串类型**（如氛围灯 `0x670000B7`）不一样：写 `writeString("java.lang.String")` 后要用

```java
byte[] bytes = v.getBytes(StandardCharsets.UTF_8);
data.writeBlob(bytes, 0, bytes.length);   // 而不是 data.writeValue
data.writeInt(0);
data.writeValue(null);
```

> 写用 `Float` 时 `writeValue(Float.valueOf(v))`。`writeValue` 的 Parcel 编码/读法见 `CarPropertyCtl.java`；可直接照抄运行，不要自行改动字段顺序。

### 3.4 area（区域）

| 属性组 | area | 含义 |
|---|---|---|
| 空调温度 `0x0200000A` | 16 / 64 / 1792 | 主驾 / 副驾 / 后排独立温区 |
| 座椅加热/通风/按摩 | 16 / 64 / 256 / 1024 | 左前主驾 / 右前副驾 / 左后 / 右后（area 0 也允许） |
| 座椅位置/记忆 | 16 / 64 | 主驾 / 副驾 |
| 车窗、循环、香氛、尾门、驾驶模式等 | 0 | 全车/单属性默认 |

（空调“前排同步”=同时写 16+64；“整车同步”=16+64+1792。`--acstep` 带多个 area 时会读第一个 area 的当前值算一次目标、把同一个目标写全部 area。）

---

## 4. 独立工具的命令行

### 4.1 `CarPropertyCtl` 参数

```
--get <id> [--area N]
--setint <id> <int> [--area N]
--setfloat <id> <float> [--area N]       # 只允许 0x0200000A
--getall-audio                             # 读取 14 个音频 DSP 属性
--seatmem <1-3> --area <16|64>             # 座椅记忆（6 帧 + 清 0）
--acstep <deltaC> <isReev 0|1> <area> [area...]   # delta 0.25~10 的绝对值
--setstrb64 <id> <base64(JSON)>            # 只允许 0x670000B7 氛围灯 JSON
--setstatusb64 <base64(JSON)>              # settings put system atmosphere_light_status
--daemon | --daemon-tcp <port>             # 常驻行协议（见 4.4）
--help
```

- `<id>` 可写 `0x0200000A` 或十进制。
- `<area>` 是十进制（默认 0）。写 `--area 16` 而不是 `0x10`。
- 成功一般打印 `ok ...`，最后 exit code 0；拒绝是 `denied ...` exit 3；binder 不可用 exit 4；`--get` 值为 null exit 5。`--acstep` 成功输出 `OK 16:23.0->23.5(16.0);64:...` 之类的摘要。
- `--getall-audio` 是 14 个音频 DSP 属性（`0x69000019` 等）的只读批量输出。

### 4.2 Python 客户端

`client/adb_car_control.py` 只使用 Python 标准库 + 系统 `adb`；可用 `python client/adb_car_control.py -h` 查看。它把每条子命令变成 `adb shell app_process ...`：

- `deploy [--file path]`：`adb push dist/adb-car-control.jar /data/local/tmp/adb-car-control.jar`
- `get SPEC [--area N]`
- `setint SPEC VALUE [--area N]`
- `setfloat SPEC VALUE [--area N]`
- `getall-audio`
- `acstep DELTA ISREEV AREAS...`
- `seatmem SLOT AREA`
- `raw -- --setint ...`：其余参数原样传给 CarPropertyCtl

常见选项：`--serial <设备序列号>` / 环境变量 `ANDROID_SERIAL`；`--adb <adb路径>` / 环境变量 `ADB`；`--jar <远端路径>`（默认 `/data/local/tmp/adb-car-control.jar`）。

### 4.3 构建（想自己编译时）

Windows（需要 JDK 17、Android SDK `platforms/android-35/android.jar`、build-tools `d8.jar`）：

```powershell
pwsh -File build.ps1
# 默认从 %USERPROFILE%\.cache\carwith-bridge-tools 取工具，可 -ToolsRoot 指定
```

Linux/macOS 等价步骤：

```bash
mkdir -p build/classes build/dex
javac -source 8 -target 8 -classpath "$ANDROID_HOME/platforms/android-35/android.jar" \
  -d build/classes src/adbcar/CarPropertyCtl.java
jar --create --file build/classes.jar -C build/classes .
java -cp "$ANDROID_HOME/build-tools/35.0.0/lib/d8.jar" com.android.tools.r8.D8 \
  --lib "$ANDROID_HOME/platforms/android-35/android.jar" --min-api 28 \
  --output build/dex build/classes.jar
jar --create --file dist/adb-car-control.jar -C build/dex classes.dex
```

### 4.4 可选常驻模式（`--daemon` / `--daemon-tcp`）

为了省掉每次 1–3 秒冷启动，可以启动常驻进程：

```bash
# 通过 stdin/stdout 行协议（自己找一种方式保持 stdin 打开）
adb shell 'app_process -Djava.class.path=/data/local/tmp/adb-car-control.jar /system/bin adbcar.CarPropertyCtl --daemon'

# 或只监听车机回环 127.0.0.1 的 TCP（推荐本机 App 内部用；不要暴露到外网）
adb shell 'nohup app_process -Djava.class.path=/data/local/tmp/adb-car-control.jar /system/bin adbcar.CarPropertyCtl --daemon-tcp 39001 >/data/local/tmp/carctl.log 2>&1 &'
adb forward tcp:39001 tcp:39001
```

行协议（UTF-8，每行一条；**操作名大写**）：

```
PING                                    -> PONG
GET <id> [area]                         -> OK value=<值>
SETINT <id> <int> [area]                -> OK ok setint 0x...=...
SETFLOAT <id> <float> [area]            -> OK ok setfloat 0x...=...
SETSTR <id> <base64(JSON)>              -> OK ok setstr ...
SETSTATUS <base64(JSON)>                -> OK ok setstatus
SEATMEM <slot 1-3> <area 16|64>         -> OK ...
STEP_AC <delta> <isReev 0|1> <area>...  -> OK 16:cur->target(HAL);64:...
QUIT                                    -> OK bye
```

`--daemon-tcp` 只绑定 `127.0.0.1`，空闲约 300s 自动退出。测试时请先 `GET` 读回当前值，再 `SET*`。

---

## 5. 已验证 / 已接入的属性表

**表注：** “实测”是 2026-12-20 同一台 SA8295 非 REEV（`ro.vendor.build.vehicle_model=E0X`）的 uid 2000 结果；当时已测的读写命令已恢复原值。没有“实测”字样的只是同路径接入/白名单内，**没有逐项实车动作验证**，请先在驻车状态小范围自测。`REEV` 判定：`getprop ro.vendor.build.vehicle_model` 为 `E0X_REEV` 或 `E0X_FL` 时按 REEV 取值。

### 5.1 车窗 / 尾门

| 功能 | 属性 ID | area | 写值 | 备注 / 实测 |
|---|---:|---:|---|---|
| 左前车窗 | `0x0C000023` | 0 | 0–100（%） | **实测** set 10 → 回读 8、set 0 → 回读 0（回读可能略有偏差） |
| 右前车窗 | `0x0C000024` | 0 | 0–100 | 可读，写未单独实测 |
| 左后车窗 | `0x0C000025` | 0 | 0–100 | 可读，写未单独实测 |
| 右后车窗 | `0x0C000026` | 0 | 0–100 | 可读，写未单独实测 |
| 全部车窗 | `0x67000093` | 0 | 非 REEV: 1=全降,2=全关；REEV: 13=全降,14=全关 | 只允许 0/1/2/13/14；`0` 不是可用动作值。中间开度要写四个单窗 |
| 尾门开度 | `0x0600000B` | 0 | 0–100（%） | 白名单内；实际动作未逐项验证 |
| 尾门真实开关/位置 | `0x6700009A` / `0x670002F3` | 0 | —只读 | 用来确认尾门状态，不是设置开度的值 |

### 5.2 座椅 / 方向盘 / 按摩

| 功能 | 属性 ID | area | 写值 | 备注 |
|---|---:|---:|---|---|
| 座椅加热 | `0x02000015` | 16/64/256/1024（左前/右前/左后/右后） | 非 REEV: 1/2/3=1~3 挡，4=关；REEV: 4/3/2=1~3 挡，1=关 | **实测** 非 REEV，area16: set 1 → 回读1，set 4 → 回读0 |
| 座椅通风 | `0x02000016` | 同上 | 同座椅加热映射 | 可读；写未单独实测 |
| 方向盘加热 | `0x6700005A` | 0 | 1/2/3=1~3 挡，4=关 | **实测** set1→回读1，set4→回读0 |
| 座椅按摩模式 | `0x67000044` | 16/64/256/1024 | 1–8 | 白名单；未实测 |
| 座椅按摩强度 | `0x67000043` | 同上 | 0–8（helper 允许范围） | 白名单；APP 的“0 关/1~3 强度”映射里 REEV 还有 1↔4、2↔3 的翻转，见源码 |
| 座椅前后滑轨 | `0x6700003F` | 16/64 | 0–100 | 主驾/副驾；未实测 |
| 座椅靠背角度 | `0x67000041` | 16/64 | 0–100 | 同上 |
| 坐垫位置 | `0x670000AF` | 16/64 | 0–100 | 同上 |
| 腿托角度 | `0x670000B0` | 16/64 | 0–100 | 同上 |
| 座椅记忆 | `0x670000B2` | 16/64 | 1–3 记忆位（0 复位） | 推荐 `--seatmem <slot> --area 16|64`：连续 6 帧 slot（每 100ms）再写 0 清触点；不要直接只写一次就想生效 |

### 5.3 空调 / 香氛

| 功能 | 属性 ID | area | 写值 | 备注 |
|---|---:|---:|---|---|
| 空调温度 | `0x0200000A` | 16 主驾 / 64 副驾 / 1792 后排 | 非 REEV: `(℃−15.5)×2`，16–30℃→1–29；REEV: 直接写 ℃，16–32 | **实测** 非 REEV 可写；`--setfloat` 写原始值，`--acstep` 自动换算。非 REEV 例：24℃→17.0；15.5℃→0.0 |
| 空调循环 | `0x02000013` | 0 | 1=内循环，2=外循环，3=双层流/自动 | **实测** 写 1/2/3 回读 0/1/2（HAL 回读有 1 的偏移）；已恢复 |
| 香氛开关 | `0x03000046` | 0 | 1=开；0 或 2=关（非 REEV=0，REEV=2） | 白名单；可读；写未单独实测 |
| 香氛浓度 | `0x03000043` | 0 | 1–3 挡 | 开香氛后写浓度（APP 顺序：先开关=1，再浓度）；可读 |
| 发动机/后座安全带报警 | `0x6700037A` | 0 | 0/1 | **实测** set0→读0 set1→读1 |

**非 REEV 空调温度换算表（常用）**

| 显示温度℃ | HAL 原始 float |
|---:|---:|
| 16.0 | 1.0 |
| 18.0 | 5.0 |
| 20.0 | 9.0 |
| 22.0 | 13.0 |
| 24.0 | 17.0 |
| 26.0 | 21.0 |
| 28.0 | 25.0 |
| 30.0 | 29.0 |

> 非 REEV 的读回 `15.5 + raw × 0.5 = 当前℃`。不喜欢手算就用 `--acstep`，它内部做同样的换算并且温度被限制在车型上下限。

### 5.4 驾驶模式 / 儿童锁 / 氛围灯 / 音频

| 功能 | 属性 ID | area | 写值 | 备注 |
|---|---:|---:|---|---|
| 单踏板模式 | `0x67000121` | 0 | 写 1=开（读1）；写 2=关（读0） | 实测（2026-11-25）；**QNX 反馈有 5–7 秒延迟**，写完等 10 秒再判断，不要连发 |
| 动能回收 | `0x04000004` | 0 | 写 1=关（读0）；2=中（读1）；3=高（读2） | 同上，5–7 秒延迟 |
| 后排安全带报警 | `0x6700037A` | 0 | 0/1 | 实测 |
| 儿童锁状态 | `0x67000097` | 256 左后 / 1024 右后 | 0=锁定（车内打不开），1=解锁 | 先读当前状态；**不要盲写切换** |
| 儿童锁切换脉冲 | `0x67000098` | 0 | 2=左后，3=右后 | 这是**脉冲切换**：先读 `0x67000097@area`，仅当已知状态 ≠ 目标时才发 → 等 350ms → 回读确认；无读数/状态未知就停手。连续触发会来回翻转，有安全风险 |
| 一键全关车门 | `0x6700008E` | 0 | 只能写 2（1 是 HAL 无效复位码） | 白名单；未逐一实测 |
| 氛围灯开关/模式/颜色/亮度 | `0x08000008`/`0x08000007`/`0x0800000D`/`0x0800000C` | 0 | 开关 0/1；模式 1–3；颜色 0–255；亮度 0–100 | `--get` 可能返回 null；未逐项实测 |
| 氛围灯设置 JSON | `0x670000B7` | 0 | `--setstrb64 0x670000B7 <base64(JSON)>` | **已实测** 写入应答 `ok setstr ...`（JSON 需含 `AmbLigColorAdj`、`AmbLigBriAdj` 等，长度 20–4096） |
| 氛围灯 settings | system `atmosphere_light_status` | — | `--setstatusb64 <base64(JSON)>` | 实测 `settings put system atmosphere_light_status` rc=0（JSON 需含 `IsAmbLightOn`、`AmbLigColorAdj`） |
| 音频 DSP | `0x69000019` 等 14 个 | 0 | — | 用 `--getall-audio` 读取；白名单有音频音量/声场/均衡器/环绕/声源等。未逐一实测写入 |
| 仪表 Display4 协议切层 | `0x6700038D` | 0 | 0/1 | **不要随便用**：SA8295 仪表原车显示层切换，1=切出 Display 4，0=恢复原厂仪表。与普通舒适控车无关 |

> 完整白名单/值域在 `CarPropertyCtl.java` 的 `isAllowedProperty` / `isAllowedArea` / `isAllowedValue` / `isAllowedFloatValue` / `isAllowedStringValue`。白名单只是给研究者的安全护栏，不是原厂安全保证。

---

## 6. 完整操作示例

**先读后写，改完恢复，并且不要把多条 `app_process` 挤在 1 秒内。**

```bash
J=/data/local/tmp/adb-car-control.jar
CLS=adbcar.CarPropertyCtl

# —— 空调：读原始值（非 REEV: 15.5+raw/2；这里 raw=15.0 -> 23.0℃），步进 +0.5℃ 给主/副驾，再回读
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --get 0x0200000A --area 16"
# 输出 value=15.0
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --acstep 0.5 0 16 64"
# 例：OK 16:23.0->23.5(16.0);64:23.0->23.5(16.0)
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --get 0x0200000A --area 16"

# —— 左前车窗开到 30%，然后关上（实测 set10 回读8；以回读为准）
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --setint 0x0C000023 30"
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --get 0x0C000023"
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --setint 0x0C000023 0"

# —— 主驾座椅加热 1 挡，再关（非 REEV；REEV 的 1/4 对调）
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --setint 0x02000015 1 --area 16"
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --setint 0x02000015 4 --area 16"

# —— 方向盘加热 1 挡，再关
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --setint 0x6700005A 1"
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --setint 0x6700005A 4"

# —— 单踏板开（等 5–7 秒反馈再回读）；关是真=2，回读0
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --setint 0x67000121 1"
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --get 0x67000121"
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --setint 0x67000121 2"

# —— 左后儿童锁：先读状态；仅当读数确定且与目标不同才发脉冲，350ms 后回读确认
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --get 0x67000097 --area 256"
# 当前 value=1（解锁），要锁上 -> 目标0 -> 发脉冲 2，等待，再读（只读）
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --setint 0x67000098 2"
sleep 0.4
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --get 0x67000097 --area 256"

# —— 全部音频 DSP 读取
adb shell "app_process -Djava.class.path=$J /system/bin $CLS --getall-audio"
```

`acstep` 的 `isReev`：本车非 REEV 填 0。先确认：
`adb shell getprop ro.vendor.build.vehicle_model` → 例如 `E0X`。

---

## 7. 2026-12-20 实车验证记录（同源 helper，uid=2000）

- 空调温度：`cmd get 0x0200000A 0x10` = 15.0 → set 22.0 → 回读 22.0 → set 24.0 → 回读 24.0 → 恢复 15.0；`--setfloat 0x0200000A 24.0 --area 16` 也成功（都是 HAL 原始值，不是 ℃）。
- 空调循环：写 1→读 0，写 2→读 1，写 3→读 2（写/读编码差 1）。
- 左前车窗：set 10 → 回读 8 → set 0 → 回读 0。
- 主驾座椅加热 `0x02000015@16`：set1→读1；set4→读0。
- 方向盘加热：set1→读1；set4→读0。
- 后排安全带报警：set0→读0；set1→读1。
- 氛围灯：`--setstrb64 0x670000B7 <JSON>` → `ok setstr ... len=486`；`settings put system atmosphere_light_status` rc=0。
- 只读：`0x02000016`、`0x03000046`、`0x03000043`、`0x67000121`、`0x04000004`、`0x0600000B`、`0x6700009A`、`0x670002F3`、四车窗 都可读。
- 没有逐项实车验证的：尾门实际动作、车门、儿童锁动作、座椅位置/记忆、按摩、音频写入、氛围灯开关/颜色等。它们在白名单/同路径里，但请你要自己先读后试。

本次整理：独立 jar 在 PC 上以 JDK 17 + Android 35 `android.jar` 编译/打包成功；**因为整理时 USB 直连不在线，这版独立 jar 尚未再装到车上重跑一遍**。上面的功能/数值来自同一台车之前用同源 helper 的实车记录；拿到车后可先做只读 `--get` 验证。

---

## 8. 注意事项 / 常见问题

1. **首次连接后确认身份**：`adb shell id` 必须是 `uid=2000(shell)`；不要用其他用户跑。`app_process` 在 shell 域才能调 `CarService`。
2. **普通 App 调不动是正常的**（SELinux `untrusted_app`），不要试图给普通 App 加权限解决；请用 adb shell / app_process。
3. `app_process: Unable to open class path file` → 检查 `adb push` 后的路径和文件是否存在：`adb shell ls -l /data/local/tmp/adb-car-control.jar`。
4. 输出 `ICarProperty binder unavailable` → 车机还没完全启动/服务未运行，或你的软件版本的 CarService 不兼容。先在车机完全启动后再试。
5. `denied property id / denied value / denied area` → helper 的白名单挡下了未授权属性或越界值。**不要为了“试试”绕过白名单**。
6. 写成功但回读“不同”：一些属性 HAL 有 1 偏移（如空调循环、驾驶模式、方向盘加热关=读 0），有的有数秒延迟（单踏板/动能回收反馈 5–7 秒）。等待后重读，并结合仪表/实车现象。
7. 一次 `app_process` 冷启动约 1–3 秒；`--seatmem` 的 6 帧序列和儿童锁的等待会更长、不要中途并发发命令。
8. `--daemon-tcp` 只绑 `127.0.0.1`；不要改用 `0.0.0.0` 或端口映射给公网。用 PC 访问就 `adb forward tcp:39001 tcp:39001`。
9. **只在自己的车、驻车状态下测试**。改空调/车窗等不会让车动，但误触儿童锁、车门、尾门仍可能造成夹伤/困人。不要对行驶中的车辆做这些操作。
10. 不是所有安卓车都这样。仅 SA8295 Android 13 实测；原厂 OTA 可能改变 Binder/权限/数值编码，或对继续使用不负责。

---

## 9. 合规与安全声明

- 本仓库仅用于**自有车辆**的兼容性研究、自动化测试和学习交流；不得用于未授权车辆、营运车辆或危害他人安全。
- 不提供绕过认证、提取车辆密钥、解除限速、篡改里程或其它违法功能。
- 原厂车控服务属于未公开接口，使用后果自负；不同车机固件/车型的兼容性不保证。车辆控制有物理风险，**请保持驻车并做好恢复原状**。
- `CarPropertyCtl.java` 的白名单与值域是按一台 SA8295 的实测结果写的；它不是完整或安全认证的车控 SDK，请把它当参考实现。
- 与奇瑞/高通/原厂供应商无关。仅因曾参考公开的 ADB 车辆数据研究经验整理。

## 10. License

MIT（见 `LICENSE` 和 `NOTICE.md`）。


