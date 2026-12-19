package caradb;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 通过 ADB（uid 2000 shell，免 Root）读取原厂全部车辆属性的独立参考实现。
 *
 * <p>原理：以 app_process 运行本类，直接调用原厂 Binder 服务
 * {@code com.mega.car.CarService → mega.car.ICar → mega.car.hardware.property.ICarProperty}。
 * 车机系统里只有普通 App（untrusted_app 域）被 SELinux 拦截；shell 域（adb shell / 本机 TCP ADB，
 * uid 2000）可以访问该服务，因此不需要 root，也不需要修改系统分区。
 *
 * <p>用法：
 * <pre>
 *   app_process -Djava.class.path=/data/local/tmp/car-adb-bridge.jar /system/bin \
 *       caradb.CarAdbBridge 23999 /data/local/tmp/vehicle_properties.json
 * </pre>
 *
 * <p>TCP 127.0.0.1:&lt;port&gt; 行协议（UTF-8，每行一条）：
 * <pre>
 *   ALL           读取目录内全部属性（约 1500+ 条）→ ALLSTART / K &lt;NAME&gt; &lt;value&gt; ... / END
 *   ALL_READABLE  仅读取 catalog 中 readable=true 的属性
 *   GET &lt;spec&gt;    单条读取（spec = 0x 十六进制 / 十进制 ID / 属性名）→ V &lt;NAME&gt; &lt;value|NULL&gt;
 *   SUB &lt;spec&gt; &lt;key&gt; [rate]  订阅属性变化（rate 0~10Hz）；立即回 K &lt;key&gt; &lt;value&gt;，变化推 E &lt;key&gt; &lt;value&gt;
 *   UNSUB &lt;key&gt;   取消某个 key 的推送（Binder 订阅本身保留到进程结束）
 *   PING          → PONG
 *   END / ALLSTART 等为写入方向，客户端不要发送
 * </pre>
 * 服务端支持多客户端轮流连接：客户端断开后继续等待下一个连接。
 * 所有读取都是只读操作；不提供写属性命令。
 */
public final class CarAdbBridge {
  private static final String CAR_SERVICE = "com.mega.car.CarService";
  private static final String ICAR_DESC = "mega.car.ICar";
  private static final String PROP_DESC = "mega.car.hardware.property.ICarProperty";
  private static final String CB_DESC = "mega.car.hardware.property.ICarPropertyEventListener";
  private static final int TX_ICAR_GET = 1;
  private static final int TX_PROP_REGISTER = 1;
  private static final int TX_PROP_GET = 4;

  /** 一条属性目录项。 */
  static final class Entry {
    final int id;
    final String name;
    final String domain;
    final String topic;
    final boolean readable;

    Entry(int id, String name, String domain, String topic, boolean readable) {
      this.id = id;
      this.name = name == null ? "" : name;
      this.domain = domain == null ? "" : domain;
      this.topic = topic == null ? "" : topic;
      this.readable = readable;
    }
  }

  static final List<Entry> CATALOG = new ArrayList<>();
  static final Map<Integer, Entry> BY_ID = new LinkedHashMap<>();
  static final Map<String, Entry> BY_NAME = new LinkedHashMap<>();
  static final Map<String, String> KEY_OWNER = new ConcurrentHashMap<>();
  static final Map<Integer, CopyOnWriteArrayList<String>> KEYS_BY_ID =
      new ConcurrentHashMap<>();
  static final Set<Integer> REGISTERED_IDS = ConcurrentHashMap.newKeySet();
  static final List<Binder> DYNAMIC_CALLBACKS = new CopyOnWriteArrayList<>();

  private static final Object SEND_LOCK = new Object();
  private static volatile BufferedWriter out;

  private CarAdbBridge() {}

  public static void main(String[] args) {
    int port = 0;
    String catalogPath = "/data/local/tmp/vehicle_properties.json";
    try {
      if (args != null && args.length > 0) port = Integer.parseInt(args[0].trim());
      if (args != null && args.length > 1) catalogPath = args[1].trim();
    } catch (Throwable ignored) {
    }
    if (port <= 0 || port > 65535) {
      System.out.println("ERR usage: CarAdbBridge <port> [vehicle_properties.json]");
      return;
    }
    try {
      loadCatalog(catalogPath);
    } catch (Throwable t) {
      System.out.println("ERR catalog: " + t);
      return;
    }
    IBinder prop;
    try {
      IBinder car = serviceManagerGet(CAR_SERVICE);
      if (car == null) {
        System.out.println("ERR no CarService (" + CAR_SERVICE + ")");
        return;
      }
      prop = getCarService(car, "property");
      if (prop == null) {
        System.out.println("ERR no ICarProperty binder");
        return;
      }
    } catch (Throwable t) {
      System.out.println("ERR binder " + t);
      return;
    }
    System.out.println(
        "READY port=" + port + " uid=" + android.os.Process.myUid()
            + " catalog=" + CATALOG.size() + " readable=" + countReadable());
    try (ServerSocket server =
        new ServerSocket(port, 2, InetAddress.getByName("127.0.0.1"))) {
      while (true) {
        Socket socket = server.accept();
        try {
          serve(socket, prop);
        } catch (Throwable ignored) {
        } finally {
          synchronized (SEND_LOCK) {
            out = null;
          }
          try {
            socket.close();
          } catch (Throwable ignored) {
          }
        }
      }
    } catch (Throwable t) {
      System.out.println("ERR server " + t);
    }
  }

  // ==================== 目录 ====================

  private static void loadCatalog(String path) throws Exception {
    byte[] raw = Files.readAllBytes(new File(path).toPath());
    JSONObject root = new JSONObject(new String(raw, StandardCharsets.UTF_8));
    JSONArray arr = root.optJSONArray("properties");
    if (arr == null) throw new IllegalStateException("missing properties[] in " + path);
    for (int i = 0; i < arr.length(); i++) {
      JSONObject o = arr.optJSONObject(i);
      if (o == null) continue;
      int id = o.optInt("id", 0);
      String name = o.optString("name", "").trim();
      if (id == 0 || name.isEmpty()) continue;
      Entry e =
          new Entry(
              id,
              name,
              o.optString("domain", ""),
              o.optString("topic", ""),
              o.optBoolean("readable", false));
      CATALOG.add(e);
      BY_ID.put(id, e);
      BY_NAME.put(name, e);
    }
  }

  private static int countReadable() {
    int n = 0;
    for (Entry e : CATALOG) if (e.readable) n++;
    return n;
  }

  private static Entry resolve(String spec) {
    if (spec == null) return null;
    String s = spec.trim();
    if (s.isEmpty()) return null;
    Entry byName = BY_NAME.get(s);
    if (byName != null) return byName;
    try {
      int id;
      if (s.startsWith("0x") || s.startsWith("0X")) {
        id = (int) Long.parseLong(s.substring(2), 16);
      } else {
        id = Integer.parseInt(s);
      }
      Entry e = BY_ID.get(id);
      if (e != null) return e;
      return new Entry(id, String.format(Locale.US, "0x%08X", id), "", "", false);
    } catch (NumberFormatException ignored) {
      return null;
    }
  }

  // ==================== TCP 会话 ====================

  private static void serve(Socket socket, IBinder prop) throws Exception {
    BufferedWriter w =
        new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
    BufferedReader r =
        new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    synchronized (SEND_LOCK) {
      out = w;
    }
    String line;
    while ((line = r.readLine()) != null) {
      String cmd = line.trim();
      if (cmd.isEmpty()) continue;
      if ("ALL".equals(cmd) || "ALL_READABLE".equals(cmd)) {
        boolean onlyReadable = "ALL_READABLE".equals(cmd);
        send("ALLSTART");
        for (Entry e : CATALOG) {
          if (onlyReadable && !e.readable) continue;
          String v = null;
          try {
            v = getProperty(prop, e.id, 0);
          } catch (Throwable ignored) {
          }
          if (v != null) send("K " + e.name + " " + oneLine(v));
        }
        send("END");
      } else if (cmd.startsWith("GET ")) {
        Entry e = resolve(cmd.substring(4));
        if (e == null) {
          send("ERR bad spec");
          continue;
        }
        String v = null;
        try {
          v = getProperty(prop, e.id, 0);
        } catch (Throwable ignored) {
        }
        send("V " + e.name + " " + (v == null ? "NULL" : oneLine(v)));
      } else if (cmd.startsWith("SUB ")) {
        String[] p = cmd.split("\\s+");
        if (p.length < 3) {
          send("ERR usage: SUB <id|name> <key> [rate]");
          continue;
        }
        Entry e = resolve(p[1]);
        if (e == null) {
          send("ERR bad spec");
          continue;
        }
        String key = p[2].trim();
        float rate = 1.0f;
        if (p.length >= 4) {
          try {
            float parsed = Float.parseFloat(p[3]);
            if (Float.isFinite(parsed) && parsed > 0f && parsed <= 10f) rate = parsed;
          } catch (Throwable ignored) {
          }
        }
        subscribe(prop, e, key, rate);
      } else if (cmd.startsWith("UNSUB ")) {
        String key = cmd.substring(6).trim();
        String owner = KEY_OWNER.remove(key);
        if (owner != null) {
          try {
            CopyOnWriteArrayList<String> list = KEYS_BY_ID.get(Integer.parseInt(owner));
            if (list != null) list.remove(key);
          } catch (Throwable ignored) {
          }
        }
        send("OK unsub " + key);
      } else if ("PING".equals(cmd)) {
        send("PONG");
      } else {
        send("ERR unknown command");
      }
    }
  }

  private static void subscribe(IBinder prop, Entry e, String key, float rate) {
    KEY_OWNER.put(key, Integer.toString(e.id));
    CopyOnWriteArrayList<String> list = KEYS_BY_ID.get(e.id);
    if (list == null) {
      list = new CopyOnWriteArrayList<>();
      CopyOnWriteArrayList<String> old = KEYS_BY_ID.putIfAbsent(e.id, list);
      if (old != null) list = old;
    }
    if (!list.contains(key)) list.add(key);
    // 每个新属性使用独立 Binder 回调（与官方实现一致：避免同 Binder 重复注册互相覆盖）。
    if (!REGISTERED_IDS.contains(e.id)) {
      Binder cb = createCallback();
      boolean ok = registerIds(prop, cb, new int[] {e.id}, new float[] {rate});
      if (ok) {
        DYNAMIC_CALLBACKS.add(cb);
        REGISTERED_IDS.add(e.id);
      }
    }
    String v = null;
    try {
      v = getProperty(prop, e.id, 0);
    } catch (Throwable ignored) {
    }
    send(v == null ? ("X " + key + " unavailable") : ("K " + key + " " + oneLine(v)));
  }

  private static void send(String line) {
    synchronized (SEND_LOCK) {
      BufferedWriter bw = out;
      if (bw == null) return;
      try {
        bw.write(line);
        bw.write('\n');
        bw.flush();
      } catch (Throwable ignored) {
      }
    }
  }

  private static String oneLine(String s) {
    if (s == null) return "";
    StringBuilder b = new StringBuilder(Math.min(s.length(), 1024));
    for (int i = 0; i < s.length() && b.length() < 1024; i++) {
      char c = s.charAt(i);
      b.append(c == '\n' || c == '\r' ? ' ' : c);
    }
    return b.toString();
  }

  // ==================== 原厂 Binder 访问 ====================

  /** 构造 ICarPropertyEventListener 回调：解析事件并推送 E/X 行。 */
  private static Binder createCallback() {
    return new Binder() {
      @Override
      protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        if (code != 1) return false;
        try {
          data.enforceInterface(CB_DESC);
          int count = data.readInt();
          for (int i = 0; i < count; i++) {
            int present = data.readInt();
            if (present == 0) continue;
            data.readInt(); // eventType
            data.readString(); // CarPropertyValue class name
            int id = data.readInt();
            int area = data.readInt();
            int status = data.readInt(); // 0 = STATUS_AVAILABLE
            data.readLong(); // timestamp
            String cls = data.readString();
            Object value;
            if ("java.lang.String".equals(cls)) {
              byte[] b = data.readBlob();
              value = b == null ? null : new String(b, StandardCharsets.UTF_8);
            } else if ("[B".equals(cls)) {
              byte[] b = data.readBlob();
              value = encodeBytes(b);
            } else {
              Object raw = data.readValue(CarAdbBridge.class.getClassLoader());
              value = stringifyValue(raw);
            }
            data.readInt(); // relative
            try {
              data.readValue(CarAdbBridge.class.getClassLoader()); // extension
            } catch (Throwable ignored) {
            }
            CopyOnWriteArrayList<String> keys = KEYS_BY_ID.get(id);
            if (keys == null || keys.isEmpty()) continue;
            if (status != 0 || value == null) {
              for (String key : keys) send("X " + key + " unavailable");
            } else {
              String text = oneLine(String.valueOf(value));
              for (String key : keys) send("E " + key + " " + text);
            }
          }
          if (reply != null) reply.writeNoException();
          return true;
        } catch (Throwable ignored) {
          return false;
        }
      }
    };
  }

  /** 注册属性监听（ICarProperty TX 1：Binder callback + int[] ids + float[] rates）。 */
  private static boolean registerIds(IBinder prop, Binder cb, int[] ids, float[] rates) {
    if (ids == null || ids.length == 0) return false;
    Parcel data = Parcel.obtain();
    Parcel reply = Parcel.obtain();
    try {
      data.writeInterfaceToken(PROP_DESC);
      data.writeStrongBinder(cb);
      data.writeIntArray(ids);
      data.writeFloatArray(rates);
      boolean ok = prop.transact(TX_PROP_REGISTER, data, reply, 0);
      reply.readException();
      return ok;
    } catch (Throwable t) {
      System.out.println("ERR register " + t);
      return false;
    } finally {
      reply.recycle();
      data.recycle();
    }
  }

  /**
   * 读取一条属性（ICarProperty TX 4）。返回文本值：String 走 writeBlob；[B 转为 hex:；
   * 其他类型走 Parcel.readValue 并格式化为字符串。
   */
  private static String getProperty(IBinder prop, int id, int area) throws Exception {
    Parcel data = Parcel.obtain();
    Parcel reply = Parcel.obtain();
    try {
      data.writeInterfaceToken(PROP_DESC);
      data.writeInt(id);
      data.writeInt(area);
      if (!prop.transact(TX_PROP_GET, data, reply, 0)) return null;
      reply.readException();
      if (reply.readInt() == 0) return null; // CarPropertyValue == null
      reply.readInt(); // id
      reply.readInt(); // area
      int status = reply.readInt();
      reply.readLong(); // timestamp
      String cls = reply.readString();
      if (status != 0) return null; // 不可用 / 默认值
      if ("java.lang.String".equals(cls)) {
        byte[] b = reply.readBlob();
        return b == null ? null : new String(b, StandardCharsets.UTF_8);
      }
      if ("[B".equals(cls)) {
        byte[] b = reply.readBlob();
        return encodeBytes(b);
      }
      Object o = reply.readValue(CarAdbBridge.class.getClassLoader());
      return stringifyValue(o);
    } finally {
      reply.recycle();
      data.recycle();
    }
  }

  /** 取原厂 CarService 的 "property" 子服务（mega.car.ICar TX 1）。 */
  private static IBinder getCarService(IBinder car, String key) throws Exception {
    Parcel data = Parcel.obtain();
    Parcel reply = Parcel.obtain();
    try {
      data.writeInterfaceToken(ICAR_DESC);
      data.writeString(key);
      if (!car.transact(TX_ICAR_GET, data, reply, 0)) return null;
      reply.readException();
      return reply.readStrongBinder();
    } finally {
      reply.recycle();
      data.recycle();
    }
  }

  private static IBinder serviceManagerGet(String name) throws Exception {
    Class<?> cls = Class.forName("android.os.ServiceManager");
    for (String mn : new String[] {"getService", "checkService", "waitForService"}) {
      try {
        Method m = cls.getMethod(mn, String.class);
        Object o = m.invoke(null, name);
        if (o instanceof IBinder) return (IBinder) o;
      } catch (Throwable ignored) {
      }
    }
    return null;
  }

  private static String encodeBytes(byte[] b) {
    if (b == null) return null;
    if (b.length > 128) return "bytes:" + b.length;
    StringBuilder sb = new StringBuilder(4 + b.length * 2);
    sb.append("hex:");
    final char[] hex = "0123456789abcdef".toCharArray();
    for (byte v : b) {
      sb.append(hex[(v >>> 4) & 0x0F]).append(hex[v & 0x0F]);
    }
    return sb.toString();
  }

  private static String stringifyValue(Object o) {
    if (o == null) return null;
    if (o instanceof double[]) return Arrays.toString((double[]) o);
    if (o instanceof int[]) return Arrays.toString((int[]) o);
    if (o instanceof float[]) return Arrays.toString((float[]) o);
    if (o instanceof byte[]) return encodeBytes((byte[]) o);
    return String.valueOf(o);
  }
}
