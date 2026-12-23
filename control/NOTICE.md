# 开源协议告知 / License Notice（ADB 控车）

`car-adb-data/control/` 下的 ADB 控车代码、文档、脚本、客户端和协议说明，
除另有注明外，均采用本目录 **MIT License** 发布。

Copyright (c) 2026 ADB Car Control contributors

任何使用、复制、修改、分发、再发布、复刻、移植、集成相关代码、脚本、
文档、协议说明或实现方法的个人或组织，均须遵守 MIT License，包括：

1. 保留原版权声明、MIT 许可声明及本 NOTICE；
2. 再分发衍生作品时附上 MIT License 全文；
3. 不得删除、隐藏或规避 LICENSE/NOTICE 中的许可信息；
4. 不得声称为原创专有作品；
5. 不得使用本项目名称或作者名义作误导性背书。

如果你不同意上述要求，请不要使用本目录内容。

## 安全声明（尤其重要）

本目录提供的是 **会改变车辆物理状态** 的控制能力（车窗、空调、座椅、尾门、
儿童锁等），与只读读取完全不同：

- 只在车辆驻车、环境安全、你本人拥有或明确授权的车辆上测试；
- 严禁在行驶中、公共道路或他人车辆上测试；
- 写入前先读取当前值，测试后恢复原值；
- 使用 helper 的白名单/值域校验，不要盲目写未知属性；
- 原厂接口可能随车型/OTA 变化，后果自负；
- 不得用于规避安全机制或非法用途。

原厂服务名、Binder 描述符、接口名、属性目录和商标归各自权利人；本项目
不授予原厂 APK、库、签名或固件的使用权。

引用格式：

```text
adb-car-control (in car-adb-data)
https://github.com/TomatoKing-SUN/car-adb-data
Copyright (c) 2026 ADB Car Control contributors
MIT License
```
