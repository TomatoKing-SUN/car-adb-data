package adbcar;

import android.os.DeadObjectException;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Standalone ADB (uid 2000 shell, no root) vehicle-property control helper.
 *
 * <p>Run with Android's app_process:
 * <pre>
 *   adb push adb-car-control.jar /data/local/tmp/
 *   adb shell "app_process -Djava.class.path=/data/local/tmp/adb-car-control.jar \
 *       /system/bin adbcar.CarPropertyCtl --get 0x0200000A --area 16"
 * </pre>
 *
 * <p>It speaks the OEM Binder directly: com.mega.car.CarService -> mega.car.ICar (TX 1,
 * "property") -> mega.car.hardware.property.ICarProperty (get TX 4, set TX 5).
 * Only a small allow-list of vehicle functions is accepted. Use at your own risk.
 * See README.md for the protocol, commands, value tables and safety notes.
 */
public final class CarPropertyCtl {
  public static final int ID_REAR_SEAT_BELT_BEEP = 0x6700037A;
  public static final int ID_E_PEDAL_MODE = 0x67000121;
  public static final int ID_REGEN_MODE = 0x04000004;
  // SequoiaCarAudio (已由实车 RockyCarSettings.apk 反编译验证的外置 A2B 功放音频 DSP 属性)
  public static final int ID_HEAD_VOLUME_TYPE = 0x69000019;
  public static final int ID_VOLUME_SURROUND_MODE = 0x6900001B;
  public static final int ID_VOLUME_VIRTUAL_MODE = 0x6900001C;
  public static final int ID_EQ_OUT_SUBWOOFER = 0x69000023;
  public static final int ID_EQ_OUT_BASS = 0x69000024;
  public static final int ID_EQ_OUT_MIDDLEBASE = 0x69000025;
  public static final int ID_EQ_OUT_ALTO = 0x69000026;
  public static final int ID_EQ_OUT_HIGHPITCHED = 0x69000027;
  public static final int ID_EQ_OUT_TREBLE = 0x69000028;
  public static final int ID_EQ_OUT_EFFECT = 0x69000029;
  public static final int ID_OUT_BALANCE = 0x6900002A;
  public static final int ID_OUT_FADER = 0x6900002B;
  public static final int ID_OUT_SOUND_FILED = 0x6900002C;
  public static final int ID_AUDIOSETTING_SOUNDBYPASS = 0x67000200;
  // SA8295 仪表 Display 4 原车协议切层开关（Adas/SRCastAaction，1=切出 Display 4，0=恢复原厂仪表）
  public static final int ID_ADAS_SRCAST_ACTION = 0x6700038D;
  // 智慧空间实车验证车辆控制属性（车窗、座椅加热/通风、方向盘加热、空调温度/循环、香氛、尾门开度、全关车门）
  public static final int ID_WINDOW_FRONTLEFT = 0x0C000023;
  public static final int ID_WINDOW_FRONTRIGHT = 0x0C000024;
  public static final int ID_WINDOW_REARLEFT = 0x0C000025;
  public static final int ID_WINDOW_REARRIGHT = 0x0C000026;
  public static final int ID_WINDOW_ALL_WINDOW_ADJUST = 0x67000093;
  public static final int ID_TRUNK_DOOR_OPEN_DEGREE = 0x0600000B;
  public static final int ID_SEAT_HEAT = 0x02000015;
  public static final int ID_SEAT_VENT = 0x02000016;
  public static final int ID_SEAT_MASSAGE_LEVEL = 0x67000043;
  public static final int ID_SEAT_MASSAGE_MODE = 0x67000044;
  public static final int ID_STEERING_WHEEL_HEATING = 0x6700005A;
  public static final int ID_AC_TEMPERATURE = 0x0200000A;
  public static final int ID_RECYCLE_DOOR_MODE = 0x02000013;
  public static final int ID_FRAGRANCE_LEVEL = 0x03000043;
  public static final int ID_FRAGRANCE_SW = 0x03000046;
  public static final int ID_DOOR_CLOSE_ALL_DOORS = 0x6700008E;
  // 只读确认用尾门真实开闭/实时位置属性（解决 0x0600000B=95 限高设置被误判为后备箱未关）
  public static final int ID_DOOR_TAILGATE_SW = 0x6700009A;
  public static final int ID_VEHICLE_DOOR_GATE_POSITION = 0x670002F3;
  // 实车验证：儿童锁（0x67000097@256/1024 + 0x67000098=2/3）与座椅位置/记忆（area 16=主驾, 64=副驾）
  public static final int ID_DOOR_CHILD_LOCK = 0x67000097;
  public static final int ID_DOOR_CHILD_LOCK_SWITCH = 0x67000098;
  public static final int ID_SEAT_X_DIRECTION = 0x6700003F;
  public static final int ID_SEAT_BACKREST_ANGLE = 0x67000041;
  public static final int ID_SEAT_CUSHION_POS = 0x670000AF;
  public static final int ID_SEAT_LEGREST_ANGLE = 0x670000B0;
  public static final int ID_SEAT_MEMORY = 0x670000B2;

  public static final int[] AUDIO_DSP_IDS = {
    ID_OUT_SOUND_FILED,
    ID_VOLUME_SURROUND_MODE,
    ID_VOLUME_VIRTUAL_MODE,
    ID_HEAD_VOLUME_TYPE,
    ID_EQ_OUT_EFFECT,
    ID_OUT_BALANCE,
    ID_OUT_FADER,
    ID_EQ_OUT_SUBWOOFER,
    ID_EQ_OUT_BASS,
    ID_EQ_OUT_MIDDLEBASE,
    ID_EQ_OUT_ALTO,
    ID_EQ_OUT_HIGHPITCHED,
    ID_EQ_OUT_TREBLE,
    ID_AUDIOSETTING_SOUNDBYPASS
  };

  // 原车氛围灯（8295，mega.car.config.Lighting / Signal.LightAmbLightSet）
  public static final int ID_AMB_LIGHT_ON_OFF = 0x08000008;
  public static final int ID_AMB_LIGHT_MODE = 0x08000007;
  public static final int ID_AMB_LIGHT_COLOR = 0x0800000D;
  public static final int ID_AMB_LIGHT_BRIGHTNESS = 0x0800000C;
  public static final int ID_AMB_LIGHT_SET = 0x670000B7;
  public static final String ID_REAR_SEAT_BELT_BEEP_HEX = "0x6700037A";
  private static final String CAR_SERVICE_NAME = "com.mega.car.CarService";
  private static final String ICAR_DESCRIPTOR = "mega.car.ICar";
  private static final String PROPERTY_KEY = "property";
  private static final String ICAR_PROPERTY_DESCRIPTOR = "mega.car.hardware.property.ICarProperty";
  private static final int TX_ICAR_GET_CAR_SERVICE = 1;
  private static final int TX_ICARPROP_GET_PROPERTY = 4;
  private static final int TX_ICARPROP_SET_PROPERTY = 5;

  private CarPropertyCtl() {}

  public interface SeatMemoryWriter {
    void write(int value) throws Exception;
  }

  public static final class SeatMemoryOutcome {
    public final int exitCode;
    public final String message;
    public final boolean primaryOk;
    public final boolean clearAttempted;
    public final boolean clearOk;

    public SeatMemoryOutcome(
        int exitCode, String message, boolean primaryOk, boolean clearAttempted, boolean clearOk) {
      this.exitCode = exitCode;
      this.message = message;
      this.primaryOk = primaryOk;
      this.clearAttempted = clearAttempted;
      this.clearOk = clearOk;
    }
  }

  /**
   * Pure-Java seat memory 6-frame + clear-0 execution: guarantees clear frame is attempted whenever
   * any frame was written, preserves primary write failure, and NEVER returns ok if clear fails.
   */
  public static SeatMemoryOutcome executeSeatMemorySequence(
      SeatMemoryWriter writer, int slot, int area, Runnable sleepStep) {
    boolean wroteAny = false;
    Throwable primaryErr = null;
    boolean clearAttempted = false;
    Throwable clearErr = null;
    try {
      for (int f = 0; f < 6; f++) {
        writer.write(slot);
        wroteAny = true;
        if (f + 1 < 6 && sleepStep != null) sleepStep.run();
      }
    } catch (Throwable t) {
      primaryErr = t;
    } finally {
      if (wroteAny) {
        clearAttempted = true;
        try {
          writer.write(0);
        } catch (Throwable resetErr) {
          clearErr = resetErr;
        }
      }
    }
    if (primaryErr != null) {
      String msg =
          "error seatmem write failed: "
              + (primaryErr.getMessage() == null ? primaryErr.getClass().getSimpleName() : primaryErr.getMessage());
      if (clearErr != null) {
        msg += " (clear failed: " + (clearErr.getMessage() == null ? clearErr.getClass().getSimpleName() : clearErr.getMessage()) + ")";
      }
      return new SeatMemoryOutcome(5, msg, false, clearAttempted, clearErr == null);
    }
    if (clearErr != null) {
      String msg =
          "error seatmem clear failed: "
              + (clearErr.getMessage() == null ? clearErr.getClass().getSimpleName() : clearErr.getMessage());
      return new SeatMemoryOutcome(6, msg, true, true, false);
    }
    return new SeatMemoryOutcome(
        0, "ok seatmem slot=" + slot + "@" + area + " (6 frames+clear)", true, clearAttempted, true);
  }

  public static void main(String[] args) {
    int code;
    try {
      code = run(args);
    } catch (Throwable t) {
      System.out.println("error: " + t.getClass().getSimpleName() + ": " + t.getMessage());
      code = 4;
    }
    System.out.flush();
    System.exit(code);
  }

  public static boolean isAllowedProperty(int propId) {
    if (propId == ID_REAR_SEAT_BELT_BEEP
        || propId == ID_E_PEDAL_MODE
        || propId == ID_REGEN_MODE
        || propId == ID_ADAS_SRCAST_ACTION
        || propId == ID_WINDOW_FRONTLEFT
        || propId == ID_WINDOW_FRONTRIGHT
        || propId == ID_WINDOW_REARLEFT
        || propId == ID_WINDOW_REARRIGHT
        || propId == ID_WINDOW_ALL_WINDOW_ADJUST
        || propId == ID_TRUNK_DOOR_OPEN_DEGREE
        || propId == ID_SEAT_HEAT
        || propId == ID_SEAT_VENT
        || propId == ID_SEAT_MASSAGE_LEVEL
        || propId == ID_SEAT_MASSAGE_MODE
        || propId == ID_STEERING_WHEEL_HEATING
        || propId == ID_AC_TEMPERATURE
        || propId == ID_RECYCLE_DOOR_MODE
        || propId == ID_FRAGRANCE_LEVEL
        || propId == ID_FRAGRANCE_SW
        || propId == ID_DOOR_CLOSE_ALL_DOORS
        || propId == ID_DOOR_TAILGATE_SW
        || propId == ID_VEHICLE_DOOR_GATE_POSITION
        || propId == ID_DOOR_CHILD_LOCK
        || propId == ID_DOOR_CHILD_LOCK_SWITCH
        || propId == ID_SEAT_X_DIRECTION
        || propId == ID_SEAT_BACKREST_ANGLE
        || propId == ID_SEAT_CUSHION_POS
        || propId == ID_SEAT_LEGREST_ANGLE
        || propId == ID_SEAT_MEMORY
      || propId == ID_AMB_LIGHT_ON_OFF
      || propId == ID_AMB_LIGHT_MODE
      || propId == ID_AMB_LIGHT_COLOR
      || propId == ID_AMB_LIGHT_BRIGHTNESS
      || propId == ID_AMB_LIGHT_SET) return true;
    for (int id : AUDIO_DSP_IDS) if (id == propId) return true;
    return false;
  }

  public static boolean isAllowedArea(int propId, int area) {
    if (propId == ID_SEAT_HEAT
        || propId == ID_SEAT_VENT
        || propId == ID_SEAT_MASSAGE_LEVEL
        || propId == ID_SEAT_MASSAGE_MODE) {
      return area == 0 || area == 16 || area == 64 || area == 256 || area == 1024;
    }
    if (propId == ID_AC_TEMPERATURE) {
      return area == 0 || area == 16 || area == 64 || area == 1792;
    }
    if (propId == ID_DOOR_CHILD_LOCK) {
      return area == 0 || area == 256 || area == 1024;
    }
    if (propId == ID_SEAT_X_DIRECTION
        || propId == ID_SEAT_BACKREST_ANGLE
        || propId == ID_SEAT_CUSHION_POS
        || propId == ID_SEAT_LEGREST_ANGLE
        || propId == ID_SEAT_MEMORY) {
      return area == 16 || area == 64;
    }
    return area == 0;
  }

  public static boolean isAllowedFloatValue(int propId, float v) {
    if (propId == ID_AC_TEMPERATURE) {
      // 非 REEV 使用 HvacUtil 档位索引 (0..30，16℃=1..30℃=29)，REEV 使用摄氏度 (16.0..32.0)
      return Float.isFinite(v) && v >= 0.0f && v <= 32.0f;
    }
    return false;
  }

  public static boolean isAllowedValue(int propId, int v) {
    if (propId == ID_ADAS_SRCAST_ACTION) return v == 0 || v == 1;
    if (propId == ID_E_PEDAL_MODE) return v == 1 || v == 2; // 1=开 2=关
    if (propId == ID_REGEN_MODE) return v >= 1 && v <= 3; // 1=关 2=中 3=高
    if (propId == ID_REAR_SEAT_BELT_BEEP) return v == 0 || v == 1;
    if (propId == ID_WINDOW_FRONTLEFT
        || propId == ID_WINDOW_FRONTRIGHT
        || propId == ID_WINDOW_REARLEFT
        || propId == ID_WINDOW_REARRIGHT
        || propId == ID_TRUNK_DOOR_OPEN_DEGREE) return v >= 0 && v <= 100;
    if (propId == ID_WINDOW_ALL_WINDOW_ADJUST) {
      return v == 0 || v == 1 || v == 2 || v == 13 || v == 14;
    }
    if (propId == ID_SEAT_HEAT || propId == ID_SEAT_VENT) return v >= 0 && v <= 4; // 智慧空间：!REEV 1/2/3/4=1~3挡/关
    if (propId == ID_SEAT_MASSAGE_LEVEL || propId == ID_SEAT_MASSAGE_MODE) return v >= 0 && v <= 8;
    if (propId == ID_STEERING_WHEEL_HEATING) return v >= 0 && v <= 4; // 智慧空间 SteerWheelHear：1~3挡/4=关
    if (propId == ID_RECYCLE_DOOR_MODE) return v >= 0 && v <= 3; // 1=内循环 2=外循环 3=双层流/自动
    if (propId == ID_FRAGRANCE_LEVEL) return v >= 0 && v <= 3;
    if (propId == ID_FRAGRANCE_SW) return v >= 0 && v <= 2; // 1=开 0/2=关
    if (propId == ID_DOOR_CLOSE_ALL_DOORS) return v == 2; // 智慧空间 DoorOpen=2（1 为 HAL 无效复位码）
    if (propId == ID_DOOR_CHILD_LOCK) return v == 0 || v == 1; // 0=锁上 1=解锁
    if (propId == ID_DOOR_CHILD_LOCK_SWITCH) return v == 2 || v == 3; // 2=提交左通道 3=提交右通道
    if (propId == ID_SEAT_X_DIRECTION
        || propId == ID_SEAT_BACKREST_ANGLE
        || propId == ID_SEAT_CUSHION_POS
        || propId == ID_SEAT_LEGREST_ANGLE) return v >= 0 && v <= 100;
    if (propId == ID_SEAT_MEMORY) return v >= 0 && v <= 3; // 1~3 记忆位，0 复位
    if (propId == ID_OUT_SOUND_FILED) return v >= 1 && v <= 5; // 1=自定义 2=全车 3=主驾 4=前排 5=后排VIP
    if (propId == ID_VOLUME_SURROUND_MODE) return v == 1 || v == 2; // 1=开 2=关
    if (propId == ID_VOLUME_VIRTUAL_MODE) return v >= 1 && v <= 4; // 1=演唱会 2=音乐厅 3=关 4=体育场
    if (propId == ID_HEAD_VOLUME_TYPE) return v >= 1 && v <= 3; // 1=共享 2=驾享 3=私享
    if (propId == ID_EQ_OUT_EFFECT) return v >= 1 && v <= 6; // 1=自定义 2=标准 3=流行 4=爵士 5=古典 6=摇滚
    if (propId == ID_OUT_BALANCE || propId == ID_OUT_FADER) return v >= 1 && v <= 15; // 8=居中
    if (propId >= ID_EQ_OUT_SUBWOOFER && propId <= ID_EQ_OUT_TREBLE) return v >= 1 && v <= 15; // 8=0dB
    if (propId == ID_AUDIOSETTING_SOUNDBYPASS) return v == 0 || v == 1;
    if (propId == ID_AMB_LIGHT_ON_OFF) return v == 0 || v == 1;
    if (propId == ID_AMB_LIGHT_MODE) return v >= 1 && v <= 3;
    if (propId == ID_AMB_LIGHT_COLOR) return v >= 0 && v <= 255;
    if (propId == ID_AMB_LIGHT_BRIGHTNESS) return v >= 0 && v <= 100;
    return false;
  }

  /** 氛围灯 JSON（AmbSetInfo）：只允许 0x670000B7，且必须是合法 JSON 字符集。 */
  public static boolean isAllowedStringValue(int propId, String v) {
    if (propId != ID_AMB_LIGHT_SET) return false;
    if (v == null || v.length() < 20 || v.length() > 4096) return false;
    if (!v.startsWith("{\"AmbLig")
        || !v.contains("\"AmbLigColorAdj\"")
        || !v.contains("\"AmbLigBriAdj\"")) return false;
    return v.matches("[0-9A-Za-z\" {},:_-]+");
  }

  /**
   * Pure-Java air-conditioning step calculation:
   * 返回 {@code float[]{curTempC, targetTempC, targetHalVal}}，读数无效时返回 {@code null}。
   */
  public static float[] stepAcTemperatureValue(float rawVal, float delta, boolean isReev) {
    if (!Float.isFinite(rawVal) || !Float.isFinite(delta)) return null;
    float curTempC;
    if (isReev) {
      if (rawVal < 15.0f || rawVal > 33.0f) return null;
      curTempC = rawVal;
    } else {
      if (rawVal < 0.0f || rawVal > 30.0f) return null;
      curTempC = 15.5f + rawVal * 0.5f;
    }
    float minTemp = 16.0f;
    float maxTemp = isReev ? 32.0f : 30.0f;
    float targetTempC = Math.round((curTempC + delta) * 2.0f) / 2.0f;
    if (targetTempC < minTemp) targetTempC = minTemp;
    if (targetTempC > maxTemp) targetTempC = maxTemp;
    float targetHalVal;
    if (isReev) {
      targetHalVal = targetTempC;
    } else if (targetTempC < 16.0f) {
      targetHalVal = 0.0f;
    } else if (targetTempC > 30.0f) {
      targetHalVal = 30.0f;
    } else {
      targetHalVal = (int) ((((double) targetTempC) - 15.5d) * 2.0d);
    }
    return new float[] {curTempC, targetTempC, targetHalVal};
  }

  public static final long AC_BURST_CACHE_TTL_MS = 600L;

  /**
   * 连续快速旋转旋钮时，QNX/CAN 空调温度回传通常有 50–300ms 延迟；
   * 若在 600ms 突发窗口内 HAL 读回值仍落在本轮突发区间 {@code [burstMin, burstMax]} 内，
   * 说明底层尚未完全同步最新目标，继续基于 {@code lastTarget} 叠加，避免连转吞格。
   */
  public static float resolveBurstAcRaw(
      float halRaw, float burstMin, float burstMax, float lastTarget, long elapsedMs) {
    if (!Float.isFinite(lastTarget)
        || !Float.isFinite(burstMin)
        || !Float.isFinite(burstMax)
        || elapsedMs < 0L
        || elapsedMs > AC_BURST_CACHE_TTL_MS) {
      return halRaw;
    }
    float lo = Math.min(burstMin, burstMax) - 0.01f;
    float hi = Math.max(burstMin, burstMax) + 0.01f;
    if (halRaw >= lo && halRaw <= hi) {
      return lastTarget;
    }
    return halRaw;
  }

  private static final class AcBurstState {
    float burstMin;
    float burstMax;
    float lastTarget;
    long updatedAtMs;
  }

  private static int runDaemon() {
    try (BufferedReader br =
        new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
      Writer out = new OutputStreamWriter(System.out, StandardCharsets.UTF_8);
      return runDaemonSession(br, out);
    } catch (Throwable ignored) {
      return 0;
    }
  }

  /**
   * Optional loopback TCP daemon: listens on 127.0.0.1 only and accepts the same line protocol as
   * --daemon (STEP_AC / SETFLOAT / GET ...), avoiding one app_process start per command. After a
   * client disconnects it waits for the next one; exits after ~300s idle.
   */
  private static int runDaemonTcp(int port) {
    java.net.ServerSocket server = null;
    try {
      server = new java.net.ServerSocket();
      server.setReuseAddress(true);
      server.bind(
          new java.net.InetSocketAddress(java.net.InetAddress.getByName("127.0.0.1"), port), 2);
      server.setSoTimeout(300000);
      System.out.println("READY");
      System.out.flush();
      while (true) {
        java.net.Socket sock;
        try {
          sock = server.accept();
        } catch (java.net.SocketTimeoutException idle) {
          return 0;
        }
        try (java.net.Socket s = sock) {
          s.setTcpNoDelay(true);
          BufferedReader br =
              new BufferedReader(
                  new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
          Writer out =
              new BufferedWriter(
                  new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));
          runDaemonSession(br, out);
        } catch (Throwable ignored) {
        }
      }
    } catch (Throwable t) {
      try {
        System.out.println("ERR daemon-tcp: " + t);
        System.out.flush();
      } catch (Throwable ignored) {
      }
      return 1;
    } finally {
      if (server != null) {
        try {
          server.close();
        } catch (Throwable ignored) {
        }
      }
    }
  }

  private static void daemonOut(Writer out, String line) {
    try {
      out.write(line);
      out.write('\n');
      out.flush();
    } catch (Throwable ignored) {
    }
  }

  private static int runDaemonSession(BufferedReader br, Writer out) {
    IBinder prop = null;
    try {
      prop = getCarPropertyBinder();
    } catch (Throwable ignored) {
    }
    Map<Integer, AcBurstState> acBurstCache = new HashMap<>();
    daemonOut(out, "READY");
    try {
      String line;
      while ((line = br.readLine()) != null) {
        String trimmed = line.trim();
        if (trimmed.isEmpty()) continue;
        if ("QUIT".equals(trimmed)) {
          daemonOut(out, "OK bye");
          return 0;
        }
        if ("PING".equals(trimmed)) {
          daemonOut(out, "PONG");
          continue;
        }
        try {
          if (prop == null || !prop.pingBinder()) {
            prop = getCarPropertyBinder();
          }
          if (prop == null) {
            daemonOut(out, "ERR ICarProperty binder unavailable");
            continue;
          }
          String resp;
          try {
            resp = handleDaemonLine(prop, trimmed, acBurstCache);
          } catch (DeadObjectException dead) {
            prop = getCarPropertyBinder();
            if (prop == null) {
              resp = "ERR ICarProperty binder unavailable";
            } else {
              resp = handleDaemonLine(prop, trimmed, acBurstCache);
            }
          }
          daemonOut(out, resp);
        } catch (Throwable t) {
          String msg = t.getMessage();
          daemonOut(
              out,
              "ERR "
                  + t.getClass().getSimpleName()
                  + (msg == null || msg.isEmpty() ? "" : (": " + msg.replace('\n', ' '))));
        }
      }
    } catch (Throwable ignored) {
    }
    return 0;
  }

  private static String handleDaemonLine(
      IBinder prop, String line, Map<Integer, AcBurstState> acBurstCache) throws Exception {
    String[] parts = line.split("\\s+");
    if (parts.length < 1) return "ERR empty";
    String op = parts[0];
    if ("GET".equals(op) && (parts.length == 2 || parts.length == 3)) {
      int propId = parsePropId(parts[1]);
      if (!isAllowedProperty(propId)) return "ERR denied property id: " + parts[1];
      int area = parts.length == 3 ? Integer.parseInt(parts[2]) : 0;
      if (!isAllowedArea(propId, area)) return "ERR denied area: " + area;
      String val = getProperty(prop, propId, area);
      return "OK value=" + (val == null ? "null" : val);
    }
    if ("SETINT".equals(op) && (parts.length == 3 || parts.length == 4)) {
      int propId = parsePropId(parts[1]);
      if (!isAllowedProperty(propId)) return "ERR denied property id: " + parts[1];
      int v0 = Integer.parseInt(parts[2]);
      int area = parts.length == 4 ? Integer.parseInt(parts[3]) : 0;
      if (!isAllowedArea(propId, area)) return "ERR denied area: " + area;
      if (!isAllowedValue(propId, v0)) return "ERR denied value: " + v0;
      setIntProperty(prop, propId, area, v0);
      return "OK ok setint 0x"
          + Integer.toHexString(propId).toUpperCase(Locale.US)
          + (area == 0 ? "" : "@" + area)
          + "="
          + v0;
    }
    if ("SETFLOAT".equals(op) && (parts.length == 3 || parts.length == 4)) {
      int propId = parsePropId(parts[1]);
      if (!isAllowedProperty(propId)) return "ERR denied property id: " + parts[1];
      float f0 = Float.parseFloat(parts[2]);
      int area = parts.length == 4 ? Integer.parseInt(parts[3]) : 0;
      if (!isAllowedArea(propId, area)) return "ERR denied area: " + area;
      if (!isAllowedFloatValue(propId, f0)) return "ERR denied value: " + f0;
      setFloatProperty(prop, propId, area, f0);
      if (propId == ID_AC_TEMPERATURE && acBurstCache != null) {
        if (area == 0) acBurstCache.clear();
        else acBurstCache.remove(area);
      }
      return "OK ok setfloat 0x"
          + Integer.toHexString(propId).toUpperCase(Locale.US)
          + (area == 0 ? "" : "@" + area)
          + "="
          + f0;
    }
    if ("SETSTR".equals(op) && parts.length == 3) {
      int propId = parsePropId(parts[1]);
      if (!isAllowedProperty(propId)) return "ERR denied property id: " + parts[1];
      if (!isAllowedArea(propId, 0)) return "ERR denied area: 0";
      String raw;
      try {
        raw =
            new String(
                android.util.Base64.decode(parts[2], android.util.Base64.DEFAULT),
                StandardCharsets.UTF_8);
      } catch (Throwable bad) {
        return "ERR denied base64";
      }
      if (!isAllowedStringValue(propId, raw)) return "ERR denied string value";
      setStringProperty(prop, propId, 0, raw);
      return "OK ok setstr 0x" + Integer.toHexString(propId).toUpperCase(Locale.US) + " len=" + raw.length();
    }
    if ("SETSTATUS".equals(op) && parts.length == 2) {
      String raw;
      try {
        raw =
            new String(
                android.util.Base64.decode(parts[1], android.util.Base64.DEFAULT),
                StandardCharsets.UTF_8);
      } catch (Throwable bad) {
        return "ERR denied base64";
      }
      if (!isAllowedStatusJson(raw)) return "ERR denied status json";
      int rc = putStatus(raw);
      return rc == 0 ? "OK ok setstatus" : "ERR setstatus";
    }
    if ("SEATMEM".equals(op) && parts.length == 3) {
      int slot = Integer.parseInt(parts[1]);
      int area = Integer.parseInt(parts[2]);
      if (slot < 1 || slot > 3 || (area != 16 && area != 64)) return "ERR denied seatmem args";
      SeatMemoryOutcome outcome =
          executeSeatMemorySequence(
              val -> setIntProperty(prop, ID_SEAT_MEMORY, area, val),
              slot,
              area,
              () -> SystemClock.sleep(100L));
      return (outcome.exitCode == 0 ? "OK " : "ERR ") + outcome.message;
    }
    if ("STEP_AC".equals(op) && parts.length >= 4 && parts.length <= 6) {
      float delta = Float.parseFloat(parts[1]);
      if (!Float.isFinite(delta) || Math.abs(delta) < 0.25f || Math.abs(delta) > 10.0f) {
        return "ERR denied delta: " + parts[1];
      }
      boolean isReev = "1".equals(parts[2]);
      int count = parts.length - 3;
      int[] areas = new int[count];
      for (int i = 0; i < count; i++) {
        int area = Integer.parseInt(parts[3 + i]);
        if (area == 0 || !isAllowedArea(ID_AC_TEMPERATURE, area)) {
          return "ERR denied area: " + area;
        }
        areas[i] = area;
      }
      // STEP_AC with several areas = "set all of them to the same target temperature"
      // （前排同步 16+64 / 整车同步 16+64+1792）。只按主驾(第一个温区)的当前值算一次目标，
      // 再把同一 HAL 目标写给全部温区——不再让各温区各读各、各步各的，避免主/副驾越调越不一致。
      boolean sync = count > 1;
      long nowMs = SystemClock.elapsedRealtime();
      float[] rawVals = new float[count];
      for (int i = 0; i < count; i++) {
        String rawStr = getProperty(prop, ID_AC_TEMPERATURE, areas[i]);
        float rawVal = Float.NaN;
        if (rawStr != null && !"null".equalsIgnoreCase(rawStr) && !rawStr.isEmpty()) {
          try {
            rawVal = Float.parseFloat(rawStr);
          } catch (NumberFormatException ignored) {
          }
        }
        rawVals[i] = rawVal;
      }
      float refRaw = rawVals[0];
      if (Float.isNaN(refRaw)) {
        return "ERR area=" + areas[0] + " current temp unreadable";
      }
      AcBurstState refBurst = acBurstCache == null ? null : acBurstCache.get(areas[0]);
      float effectiveRaw = refRaw;
      boolean usedBurst = false;
      if (refBurst != null) {
        float resolved =
            resolveBurstAcRaw(
                refRaw,
                refBurst.burstMin,
                refBurst.burstMax,
                refBurst.lastTarget,
                nowMs - refBurst.updatedAtMs);
        if (Math.abs(resolved - refRaw) > 0.001f) {
          effectiveRaw = resolved;
          usedBurst = true;
        }
      }
      float[] stepped = stepAcTemperatureValue(effectiveRaw, delta, isReev);
      if (stepped == null || !isAllowedFloatValue(ID_AC_TEMPERATURE, stepped[2])) {
        return "ERR area=" + areas[0] + " invalid raw=" + effectiveRaw;
      }
      float targetHal = stepped[2];
      for (int i = 0; i < count; i++) {
        setFloatProperty(prop, ID_AC_TEMPERATURE, areas[i], targetHal);
      }
      if (acBurstCache != null) {
        for (int i = 0; i < count; i++) {
          int area = areas[i];
          float rawVal = Float.isNaN(rawVals[i]) ? refRaw : rawVals[i];
          AcBurstState burst = acBurstCache.get(area);
          boolean resetBurst;
          if (i == 0) {
            resetBurst =
                burst == null
                    || nowMs - burst.updatedAtMs > AC_BURST_CACHE_TTL_MS
                    || (!usedBurst && Math.abs(rawVal - burst.lastTarget) > 0.01f);
          } else {
            // 同步写入的其它温区：以本步读数重新建立 burst 区间（快速连转会跟主驾同一目标）
            resetBurst = true;
          }
          if (resetBurst) {
            AcBurstState st = new AcBurstState();
            st.burstMin = Math.min(rawVal, targetHal);
            st.burstMax = Math.max(rawVal, targetHal);
            st.lastTarget = targetHal;
            st.updatedAtMs = nowMs;
            acBurstCache.put(area, st);
          } else {
            burst.burstMin = Math.min(burst.burstMin, Math.min(rawVal, targetHal));
            burst.burstMax = Math.max(burst.burstMax, Math.max(rawVal, targetHal));
            burst.lastTarget = targetHal;
            burst.updatedAtMs = nowMs;
          }
        }
      }
      StringBuilder summary = new StringBuilder();
      for (int i = 0; i < count; i++) {
        float rawVal = Float.isNaN(rawVals[i]) ? refRaw : rawVals[i];
        float curTempC = isReev ? rawVal : 15.5f + rawVal * 0.5f;
        if (summary.length() > 0) summary.append(';');
        summary.append(
            String.format(
                Locale.US,
                "%d:%.1f->%.1f(%.1f)",
                areas[i],
                curTempC,
                stepped[1],
                targetHal));
      }
      return "OK " + summary;
    }
    return "ERR invalid daemon cmd";
  }

  private static final String USAGE =
      String.join(
          "\n",
          "adbcar.CarPropertyCtl - standalone ADB (uid 2000) vehicle property control",
          "  --get <id> [--area N]",
          "  --setint <id> <int> [--area N]",
          "  --setfloat <id> <float> [--area N]   (AC temperature 0x0200000A only)",
          "  --getall-audio",
          "  --seatmem <1-3> --area <16|64>",
          "  --acstep <deltaC> <isReev 0|1> <area> [area...]",
          "  --setstrb64 <id> <base64-json>        (0x670000B7 ambience)",
          "  --setstatusb64 <base64-json>          (settings system atmosphere_light_status)",
          "  --daemon | --daemon-tcp <port>        (line protocol; loopback only)",
          "  id: hex 0x... or decimal; area: decimal (default 0). See README.md.");

  private static int run(String[] args) throws Exception {
    if (args == null || args.length < 1) {
      System.out.println(USAGE);
      return 2;
    }
    if ("--help".equals(args[0]) || "-h".equals(args[0])) {
      System.out.println(USAGE);
      return 0;
    }
    String cmd = args[0];
    if ("--daemon".equals(cmd)) {
      return runDaemon();
    }
    if ("--daemon-tcp".equals(cmd)) {
      if (args.length != 2) {
        System.out.println("usage: --daemon-tcp <port>");
        return 2;
      }
      int port;
      try {
        port = Integer.parseInt(args[1].trim());
      } catch (Throwable bad) {
        System.out.println("denied port");
        return 3;
      }
      if (port < 1024 || port > 65535) {
        System.out.println("denied port");
        return 3;
      }
      return runDaemonTcp(port);
    }
    if ("--acstep".equals(cmd)) {
      // One-shot variant: read once, compute one target, write the same target to all areas.
      if (args.length < 4 || args.length > 6) {
        System.out.println("denied args");
        return 3;
      }
      StringBuilder req =
          new StringBuilder("STEP_AC ").append(args[1]).append(' ').append(args[2]);
      for (int i = 3; i < args.length; i++) {
        int area;
        try {
          area = Integer.parseInt(args[i].trim());
        } catch (Throwable bad) {
          System.out.println("denied area");
          return 3;
        }
        if (area != 16 && area != 64 && area != 1792) {
          System.out.println("denied area");
          return 3;
        }
        req.append(' ').append(area);
      }
      IBinder prop = getCarPropertyBinder();
      if (prop == null) {
        System.out.println("error ICarProperty binder unavailable");
        return 4;
      }
      String resp = handleDaemonLine(prop, req.toString(), new HashMap<>());
      if (resp != null && resp.startsWith("OK ")) {
        System.out.println("ok " + resp.substring(3));
        return 0;
      }
      System.out.println(resp == null ? "ERR acstep" : resp);
      return 3;
    }
    if ("--seatmem".equals(cmd) && args.length == 4 && "--area".equals(args[2])) {
      int slot;
      int area;
      try {
        slot = Integer.parseInt(args[1].trim());
        area = Integer.parseInt(args[3].trim());
      } catch (Throwable bad) {
        System.out.println("denied args");
        return 3;
      }
      if (slot < 1 || slot > 3 || (area != 16 && area != 64)) {
        System.out.println("denied seatmem args");
        return 3;
      }
      IBinder prop = getCarPropertyBinder();
      if (prop == null) {
        System.out.println("ICarProperty binder unavailable");
        return 4;
      }
      SeatMemoryOutcome outcome =
          executeSeatMemorySequence(
              val -> setIntProperty(prop, ID_SEAT_MEMORY, area, val),
              slot,
              area,
              () -> SystemClock.sleep(100L));
      System.out.println(outcome.message);
      return outcome.exitCode;
    }
    if ("--getall-audio".equals(cmd) && args.length == 1) {
      IBinder prop = getCarPropertyBinder();
      if (prop == null) {
        System.out.println("ICarProperty binder unavailable");
        return 4;
      }
      for (int id : AUDIO_DSP_IDS) {
        String hex = String.format("0x%08X", id);
        try {
          String val = getProperty(prop, id);
          System.out.println(hex + "=" + (val == null ? "null" : val));
        } catch (Throwable t) {
          System.out.println(hex + "=err:" + t.getClass().getSimpleName());
        }
      }
      return 0;
    }
    if ("--setstatusb64".equals(cmd) && args.length == 2) {
      String raw;
      try {
        raw =
            new String(
                android.util.Base64.decode(args[1].trim(), android.util.Base64.DEFAULT),
                StandardCharsets.UTF_8);
      } catch (Throwable bad) {
        System.out.println("denied base64");
        return 3;
      }
      if (!isAllowedStatusJson(raw)) {
        System.out.println("denied status json");
        return 3;
      }
      int rc = putStatus(raw);
      System.out.println(rc == 0 ? "ok setstatus" : "fail setstatus");
      return rc == 0 ? 0 : 4;
    }
    if (args.length < 2) {
      System.out.println("usage: --get <hex> | --setint <hex> <val> | --getall-audio");
      return 2;
    }
    int propId = parsePropId(args[1]);
    if (!isAllowedProperty(propId)) {
      System.out.println("denied property id: " + args[1]);
      return 3;
    }
    IBinder prop = getCarPropertyBinder();
    if (prop == null) {
      System.out.println("ICarProperty binder unavailable");
      return 4;
    }
    if ("--get".equals(cmd) && (args.length == 2 || (args.length == 4 && "--area".equals(args[2])))) {
      int area = 0;
      if (args.length == 4) {
        try {
          area = Integer.parseInt(args[3].trim());
        } catch (Throwable bad) {
          System.out.println("denied area: " + args[3]);
          return 3;
        }
        if (!isAllowedArea(propId, area)) {
          System.out.println("denied area: " + args[3]);
          return 3;
        }
      }
      String val = getProperty(prop, propId, area);
      System.out.println("value=" + (val == null ? "null" : val));
      return val == null ? 5 : 0;
    }
    if ("--setint".equals(cmd) && (args.length == 3 || (args.length == 5 && "--area".equals(args[3])))) {
      int v0;
      int area = 0;
      try {
        v0 = Integer.parseInt(args[2].trim());
        if (args.length == 5) area = Integer.parseInt(args[4].trim());
      } catch (Throwable bad) {
        System.out.println("denied value: " + args[2]);
        return 3;
      }
      if (!isAllowedArea(propId, area)) {
        System.out.println("denied area: " + area);
        return 3;
      }
      if (!isAllowedValue(propId, v0)) {
        System.out.println("denied value: " + args[2]);
        return 3;
      }
      setIntProperty(prop, propId, area, v0);
      System.out.println(
          "ok setint 0x" + Integer.toHexString(propId).toUpperCase() + (area == 0 ? "" : "@" + area) + "=" + v0);
      return 0;
    }
    if ("--setfloat".equals(cmd) && (args.length == 3 || (args.length == 5 && "--area".equals(args[3])))) {
      float f0;
      int area = 0;
      try {
        f0 = Float.parseFloat(args[2].trim());
        if (args.length == 5) area = Integer.parseInt(args[4].trim());
      } catch (Throwable bad) {
        System.out.println("denied value: " + args[2]);
        return 3;
      }
      if (!isAllowedArea(propId, area)) {
        System.out.println("denied area: " + area);
        return 3;
      }
      if (!isAllowedFloatValue(propId, f0)) {
        System.out.println("denied value: " + args[2]);
        return 3;
      }
      setFloatProperty(prop, propId, area, f0);
      System.out.println(
          "ok setfloat 0x" + Integer.toHexString(propId).toUpperCase() + (area == 0 ? "" : "@" + area) + "=" + f0);
      return 0;
    }
    if ("--setstrb64".equals(cmd) && args.length == 3) {
      String raw;
      try {
        raw =
            new String(
                android.util.Base64.decode(args[2].trim(), android.util.Base64.DEFAULT),
                StandardCharsets.UTF_8);
      } catch (Throwable bad) {
        System.out.println("denied base64");
        return 3;
      }
      if (!isAllowedArea(propId, 0) || !isAllowedStringValue(propId, raw)) {
        System.out.println("denied string value");
        return 3;
      }
      setStringProperty(prop, propId, 0, raw);
      System.out.println(
          "ok setstr 0x" + Integer.toHexString(propId).toUpperCase(Locale.US) + " len=" + raw.length());
      return 0;
    }
    System.out.println("invalid args");
    return 2;
  }

  private static int parsePropId(String s) {
    if (s == null) return 0;
    String t = s.trim();
    if (t.startsWith("0x") || t.startsWith("0X")) {
      return (int) Long.parseLong(t.substring(2), 16);
    }
    return Integer.parseInt(t);
  }

  private static IBinder getCarPropertyBinder() throws Exception {
    Class<?> sm = Class.forName("android.os.ServiceManager");
    IBinder carService = null;
    for (String mName : new String[] {"getService", "checkService"}) {
      try {
        Method m = sm.getMethod(mName, String.class);
        Object res = m.invoke(null, CAR_SERVICE_NAME);
        if (res instanceof IBinder) {
          carService = (IBinder) res;
          break;
        }
      } catch (Throwable ignored) {
      }
    }
    if (carService == null) return null;
    Parcel data = Parcel.obtain();
    Parcel reply = Parcel.obtain();
    try {
      data.writeInterfaceToken(ICAR_DESCRIPTOR);
      data.writeString(PROPERTY_KEY);
      boolean ok = carService.transact(TX_ICAR_GET_CAR_SERVICE, data, reply, 0);
      if (!ok) return null;
      reply.readException();
      return reply.readStrongBinder();
    } finally {
      data.recycle();
      reply.recycle();
    }
  }

  private static void setIntProperty(IBinder prop, int propId, int area, int v) throws Exception {
    Parcel data = Parcel.obtain();
    Parcel reply = Parcel.obtain();
    try {
      data.writeInterfaceToken(ICAR_PROPERTY_DESCRIPTOR);
      data.writeInt(1); // CarPropertyValue != null
      data.writeInt(propId);
      data.writeInt(area);
      data.writeInt(0); // status
      data.writeLong(SystemClock.uptimeMillis());
      data.writeString(Integer.class.getName()); // java.lang.Integer
      data.writeValue(Integer.valueOf(v));
      data.writeInt(0);
      data.writeValue(null);
      boolean ok = prop.transact(TX_ICARPROP_SET_PROPERTY, data, reply, 0);
      if (!ok) throw new IllegalStateException("ICarProperty.transact(5) returned false");
      reply.readException();
    } finally {
      data.recycle();
      reply.recycle();
    }
  }

  private static void setFloatProperty(IBinder prop, int propId, int area, float v) throws Exception {
    Parcel data = Parcel.obtain();
    Parcel reply = Parcel.obtain();
    try {
      data.writeInterfaceToken(ICAR_PROPERTY_DESCRIPTOR);
      data.writeInt(1); // CarPropertyValue != null
      data.writeInt(propId);
      data.writeInt(area);
      data.writeInt(0); // status
      data.writeLong(SystemClock.uptimeMillis());
      data.writeString(Float.class.getName()); // java.lang.Float
      data.writeValue(Float.valueOf(v));
      data.writeInt(0);
      data.writeValue(null);
      boolean ok = prop.transact(TX_ICARPROP_SET_PROPERTY, data, reply, 0);
      if (!ok) throw new IllegalStateException("ICarProperty.transact(5) returned false");
      reply.readException();
    } finally {
      data.recycle();
      reply.recycle();
    }
  }

  /** 原车氛围灯状态 JSON（atmosphere_light_status）的校验。 */
  public static boolean isAllowedStatusJson(String v) {
    if (v == null || v.length() < 20 || v.length() > 4096) return false;
    if (!v.startsWith("{\"") || !v.contains("\"IsAmbLightOn\"") || !v.contains("\"AmbLigColorAdj\""))
      return false;
    return v.matches("[0-9A-Za-z\" {},:_-]+");
  }

  /** Write Settings.System (atmosphere_light_status) with the built-in settings command. */
  private static int putStatus(String json) {
    try {
      Process p =
          new ProcessBuilder("/system/bin/settings", "put", "system", "atmosphere_light_status", json)
              .redirectErrorStream(true)
              .start();
      boolean done = p.waitFor(2000L, java.util.concurrent.TimeUnit.MILLISECONDS);
      if (!done) {
        p.destroy();
        return -1;
      }
      return p.exitValue();
    } catch (Throwable t) {
      return -1;
    }
  }

  private static void setStringProperty(IBinder prop, int propId, int area, String v) throws Exception {
    Parcel data = Parcel.obtain();
    Parcel reply = Parcel.obtain();
    try {
      data.writeInterfaceToken(ICAR_PROPERTY_DESCRIPTOR);
      data.writeInt(1); // CarPropertyValue != null
      data.writeInt(propId);
      data.writeInt(area);
      data.writeInt(0); // status
      data.writeLong(SystemClock.uptimeMillis());
      data.writeString(String.class.getName()); // java.lang.String
      // String 类型在 CarPropertyValue.writeToParcel 里走 MegaParcel.writeBlob（不是 writeValue）
      byte[] bytes = v.getBytes(StandardCharsets.UTF_8);
      data.writeBlob(bytes, 0, bytes.length);
      data.writeInt(0);
      data.writeValue(null);
      boolean ok = prop.transact(TX_ICARPROP_SET_PROPERTY, data, reply, 0);
      if (!ok) throw new IllegalStateException("ICarProperty.transact(5) returned false");
      reply.readException();
    } finally {
      data.recycle();
      reply.recycle();
    }
  }

  private static String getProperty(IBinder prop, int propId) throws Exception {
    return getProperty(prop, propId, 0);
  }

  private static String getProperty(IBinder prop, int propId, int area) throws Exception {
    Parcel data = Parcel.obtain();
    Parcel reply = Parcel.obtain();
    try {
      data.writeInterfaceToken(ICAR_PROPERTY_DESCRIPTOR);
      data.writeInt(propId);
      data.writeInt(area);
      boolean ok = prop.transact(TX_ICARPROP_GET_PROPERTY, data, reply, 0);
      if (!ok) return null;
      reply.readException();
      if (reply.readInt() == 0) return null; // null CarPropertyValue
      reply.readInt(); // id
      reply.readInt(); // area
      reply.readInt(); // status
      reply.readLong(); // timestamp
      String type = reply.readString(); // type class name
      Object val;
      if ("java.lang.String".equals(type)) {
        byte[] blob = reply.readBlob();
        val = blob == null ? null : new String(blob, StandardCharsets.UTF_8);
      } else if ("[B".equals(type)) {
        val = reply.readBlob();
      } else {
        val = reply.readValue(CarPropertyCtl.class.getClassLoader());
      }
      return val == null ? null : String.valueOf(val).trim();
    } finally {
      data.recycle();
      reply.recycle();
    }
  }
}


