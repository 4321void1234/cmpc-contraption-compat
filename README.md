# CMPC Contraption Compat
由deepseek v4 flash 制作
让 [Create More: Package Couriers](https://github.com/rekales/create-more-package-couriers) 的纸飞机
能把包裹送到装在 **Create 动态结构（活塞/轴承/矿车/火车，以及 Simulated / Create Aeronautics
物理化载具）** 上的置物台。

原版 CMPC 把置物台当成"世界里静止的方块"来寻址，可置物台一旦被装配进动态结构，就进了
Create 的 `Contraption` / `MountedStorageManager`，CMPC 自然找不到它——于是纸飞机飞到
空中就消失，或者干脆不去。这个模组在服务端持续追踪动态结构上的置物台，把"目标"实时注册给
CMPC 的飞机管理器，投递按**目标实例**判定，避免本模组注册的载具目标与世界同名置物台
发生地址冲突（世界置物台仍按原版逻辑正常收货）。

## 兼容性

| 依赖 | 版本 |
| --- | --- |
| Minecraft | 1.21.1 |
| NeoForge | 21.1.x（21.1.228+） |
| Create | 6.0.10 |
| Create More: Package Couriers | 2.3.0 |
| Simulated / Sable（可选） | 2.0.3 |

Sable 只在有物理化载具（Simulated / Create Aeronautics）时才需要。只玩普通矿车/火车
动态结构可以不装 Sable。

## 安装

把构建出的 jar 放进 **服务端和客户端** 的 `mods` 目录即可（单机时客户端就是服务端）。
逻辑全部跑在服务端，客户端装它只是为了让服务端能加载到模组。

## 构建



1. 安装 JDK 21 和 Gradle 8.x；
2. 把 `local.properties.example` 复制为 `local.properties`，填两个路径：
   - `mc_home`：你的 `.minecraft` 目录；
   - `pack_mods`：装了 Create / CMPC / Sable 的整合包 `mods` 目录；
3. 构建：

```
gradle build
```

产物在 `build/libs/cmpc-contraption-compat-<版本>.jar`。

> 如果 Windows 杀软在构建时打印一段 `AccessDeniedException`（zipfs 关闭时的
> `toRealPath` 报错），不影响构建结果——构建脚本已 fork 独立 javac 进程绕过，
> 看到 `BUILD SUCCESSFUL` 即代表成功。

> 提示：路径用正斜杠（`D:/MC/.minecraft`），否则反斜杠会被 Properties 转义吃掉。
> 也支持命令行覆盖：`gradle build -Pmc_home=D:/MC/.minecraft -Ppack_mods=D:/MC/.minecraft/versions/Mechanomania/mods`

## 使用

和原版 CMPC 一样：在置物台旁放告示牌，第一行写目标名，纸飞机写上
同一个目标名即可送达。放在动态结构（矿车、火车、物理化载具）上的置物台同样支持。

## 已知限制

- **载具所在区块卸载后，目标会过期**：追踪器按 20 tick 的缓存跟踪载具，载具卸载后
  目标失效，此时纸飞机会飞向世界里同名的置物台（若有）。想让远处载具持续收货，
  需要让载具保持加载（例如在载具旁放区块加载器）。
- 只支持 Create 置物台（`DepotBlockEntity`）作为投递点，不支持 CMPC 的收件箱。
- 漏斗/溜槽漏到置物台的物品，和徒手放置一样会正常触发发货；如果没触发，先确认
  置物台确实在结构装配表内（用 `/cmpc` 相关指令或装配器查看）。

## 版本历史

- **1.2.4**：正式版。移除诊断日志，保留追踪器降噪日志；追踪判定改为按目标实例，
  修复本模组早期版本中"载具目标与世界同名置物台按地址冲突、飞机被世界置物台截走"
  的自身问题（上游 CMPC/Create 无此 bug）。
- **1.2.0**：支持 Sable 物理化载具子世界的置物台；引入 `isTrackedTarget` 实例级判定。
- **1.0.0**：初版，支持普通 Create 动态结构上的置物台。

## 许可

MIT，见 `LICENSE`。与 Create / CMPC / Sable 的商标与版权无关。

