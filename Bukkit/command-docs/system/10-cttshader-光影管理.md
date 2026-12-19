# 光影后处理管理（/cttshader）

> **根指令**：`/chotentechshader`（别名：`/cttshader`、`/shader`）
> **权限**：`chotentech.command.shader`（默认：OP）
> **源码**：`Bukkit/src/main/kotlin/io/github/zzzyyylllty/chotentech/command/ShaderCommand.kt`、`Bukkit/src/main/kotlin/io/github/zzzyyylllty/chotentech/shader/PostEffectManager.kt`
> **版本要求**：Minecraft Java Edition 26.3 或更新版本；26.2 及更早版本不支持。

## 功能概述

管理员可以给在线玩家启用或移除资源包定义的屏幕后处理效果。管理器直接修改 26.3+ 服务端玩家的后处理列表，并立即发送更新包；不执行 `/posteffect` 命令，也不需要修改核心着色器。

自定义效果 ID 使用 `kangelshader` 命名空间。服务器侧光影资源位于 `plugins/CraftEngine/resources/kangelshader`。目标玩家客户端必须已加载相应资源包定义；插件只发送效果 ID，不会自行分发资源包。

## 指令总览

| 完整指令 | 说明 | 执行者 |
|---|---|---|
| `/cttshader` | 显示用法和支持的效果名 | 玩家 / 控制台 |
| `/cttshader add <玩家> <效果>` | 给在线玩家添加效果 | 玩家 / 控制台 |
| `/cttshader remove <玩家> <效果>` | 移除指定效果 | 玩家 / 控制台 |
| `/cttshader clear <玩家>` | 清除该玩家全部后处理效果 | 玩家 / 控制台 |
| `/cttshader list <玩家>` | 查看该玩家当前启用的效果 | 玩家 / 控制台 |

`<玩家>` 使用在线玩家名自动补全。效果参数支持自动补全，也可写成 `kangelshader:<效果名>`。重复添加已启用的效果会失败；`remove` 只移除指定效果。

## 支持效果

| 类别 | 效果 ID | 说明 |
|---|---|---|
| 旋转 | `rotation_15`、`rotation_30`、`rotation_45` | 固定角度旋转；边缘通过放大画面减少露空 |
| 遮幅 / 暗角 | `letterbox`、`vignette` | 黑色宽银幕边缘、中心外缘渐暗 |
| 亮度 / 明度 / 对比度 | `brightness_up`、`brightness_down`、`lightness_up`、`lightness_down`、`contrast_high`、`contrast_low` | 调整最终画面颜色 |
| 色彩 | `hue_warm`、`hue_cool`、`saturation_high`、`saturation_low`、`grayscale`、`invert` | 色调、饱和度、灰度和反色 |
| 画面采样 | `blur`、`pixelate`、`chromatic_aberration`、`noise`、`scanlines` | 模糊、像素化、色散、噪点和扫描线 |

旋转目前提供 15°、30°、45° 固定档位，不支持连续角度或 FOV 调整。模糊等多次采样效果可能增加客户端 GPU 负载。

## 使用示例

```text
/cttshader add Steve vignette
/cttshader add Steve kangelshader:rotation_15
/cttshader list Steve
/cttshader remove Steve vignette
/cttshader clear Steve
```

## 备注 / 注意事项

- 本功能仅在服务端检测到 Minecraft 26.3+ 时工作。低版本添加、移除或清除操作会提示版本不受支持；`list` 无法读取服务端效果列表时会提示检查版本。
- 资源包必须包含对应的 `assets/kangelshader/post_effect/*.json` 和着色器文件，并已发送且由客户端加载。
- 多个启用的效果会由客户端按后处理链规则共同处理；最终画面也可能受其他资源包或光影包影响。
- 效果状态属于服务端玩家对象的运行时状态，插件不会保存跨重启配置。
- `clear` 会清空目标玩家当前的全部后处理效果列表，包括其他机制加入的效果。
- 操作要求在 Bukkit 主线程执行；发送失败时会写入服务器日志。
