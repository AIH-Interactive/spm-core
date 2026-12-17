# Omni Morph Lua API 分工与补充指南

[Core 移植计划](LUA_API_PORTING_PLAN.md) 仅覆盖公用库。下文列出的模组职责用于说明边界，不属于 Core 验收项。

适用版本为 spm-core `omm-extra-lua` 合入 `release/1.4.0` 后的 `8fd2caf`，对照 `refs/omni-morph` 的 `261e0b40`。结论来自源码注册和调用路径，未验证脚本行为等价。旧报告以 `9dd8268` 为基线，其缺口清单已过时。对比 `d5c381c..8fd2caf`，`script-lua` 与 `format-figura` 无文件差异。底层动画、预算等改动仍可能改变运行结果。

**控件、动作轮、按键的游戏实现留在模组。** Lua 名称可以由模组注册。若其他宿主也需要读取同一脚本，再把控件定义、值校验、页面数据和回调管理拆到 Core。普通 Avatar 的 28 个注册名中，Core 现有 14 个同名入口，另 14 个没有独立入口。缺少入口不等于 Core 应补齐它。

## 控件和动作的函数边界

| Lua 调用 | 可共享的部分 | 必须留在模组的部分 |
| --- | --- | --- |
| `avatar_controls:newToggle/newSlider/newEnum/newColor/newText/newNumber` | ID、类型、选项、上下限、默认值和校验 | 创建实际控件、绘制、焦点、文本输入、鼠标拖动 |
| `newPage/newTab/newLabel/newSeparator` 与 `openPage/open_page` | 页面树、顺序、标签数据 | 打开界面。参考实现直接调用 `AvatarControlsScreen.open(owner, page)` |
| `getControls/getControl/getTypes/get/set/reset/resetAll/remove/clear` | 每个实例独立保存定义和值，约束值类型 | 配置落盘、跨玩家同步、权限和界面刷新 |
| `newButton/newAction/press/setOnChange/onChange` | 记录回调，按脚本预算分发合法变更 | 判断真实点击来源、处理游戏操作。脚本调用 press 不应直接模拟系统按键 |
| `newKeybind`、`keybinds:newKeybind/fromVanilla` | 键名、默认绑定描述 | 注册、冲突处理、重映射、读取按下状态和拦截输入 |
| `action_wheel:newPage/newAction/setPage/getPage` | 页、槽位、标题、选中值与回调表 | 轮盘绘制、图标资源、鼠标命中、滚轮和实际执行权限 |
| `ysm_actions:getActions/getAction/getWheelLayout/swapWheelPageSlots/compactWheelPage` | 从动作目录查询、排列槽位 | 玩家配置与轮盘界面更新 |
| `ysm_actions:bindAction/bindWheelPageSlot/refreshWheel/trigger/stop` | 动作 ID 解析、本地播放请求、时间与状态查询 | 键位绑定、刷新界面、确定目标实体、授权及同步 |

这些控件入口目前未在 Core 注册。以滑块为例，脚本声明范围后，模组负责拖动，将值送回同一实例校验并触发回调。脚本直接调用 set 也应走同一套校验。补充前先对照参考实现确认越界、重复赋值、重置及回调重入行为。

## 普通 Avatar 注册表逐项核对

| 已有同名入口（14） | 当前能力和后续边界 |
| --- | --- |
| `json` | 已有 serialize、deserialize、isSerializable 和全局 parseJson、toJson。参考 API 的 newBuilder、newArray、newObject 仍需单独评估，尤其注意空表和数组的区别 |
| `vectors`、`matrices` | 颜色转换、轴旋转、方向转换、2/3/4 阶矩阵、逆矩阵和转置已有实现。纯运算可继续补，依赖相机的投影由模组提供视图参数 |
| `events` | 已有 getEvents、clear、命名注册与移除、长度操作。Core 触发初始化、tick 和渲染阶段事件。KEY_PRESS 等事件有表项仍需模组通过 dispatchEvent 送入参数并处理取消语义 |
| `animations` | 已有 getAnimations、getPlaying、stopAll、动画对象 sample、getPlayState、setPlaying。采样返回 pos、rot、scale、driven。补 Molang 接口时要区分纯表达式与游戏查询 |
| `vanilla_model` | Core 保存部件状态，模组匹配游戏版本的原版部件并应用姿态 |
| `world`、`client`、`avatar` | 已有 getTime、getRainGradient、getFPS、getEntityName 等有限查询。模组采集世界、客户端和实体信息，Core 可读取快照或归档元数据 |
| `host`、`renderer`、`sounds`、`particles` | isHost 读快照。setActionbar、setShadowRadius、setRenderHUD、playSound、stopSound、newParticle 生成命令，由模组校验和执行 |
| `pings` | 可复用 Lua 处理器注册。发送、接收、身份、限流和授权归模组 |

| 尚无同名入口（14） | 建议归属 |
| --- | --- |
| `avatar_controls`、`action_wheel`、`keybinds`、`ysm_actions` | 见上表。实际交互归模组 |
| `ysm_model` | getPart、getParts、getRootParts、getLocator、getLocators 适合基于模型数据提供。游戏实体挂点和最终渲染空间由模组解析 |
| `ysm_display` | getFood、getExperienceLevel、getMovementInput、getEffectLevel、isSynced 的数据来自模组。Core 可读取已授权快照 |
| `textures`、`resources` | 归档目录与有预算的 CPU 数据处理可共享。资源包查找、动态纹理注册和 GPU 上传归模组 |
| `data`、`config`、`file`、`net` | 内存缓冲和编解码可共享。路径授权、持久化、文件流和网络连接归宿主 |
| `nameplate`、`raycast` | 文本样式数据和几何求交可共享。名牌绘制、区块与实体碰撞查询归模组 |

## 注册表以外的入口

- `script-lua` 已提供 math.map、shortAngle、lerpAngle、log、loadstring 和有预算的 JSON 转换。归档 listFiles、logJson、logTable 等由 Figura 运行时提供。归档枚举无需开放宿主文件系统。
- `models` 已有部件表。后续优先核对 getParent、getChildren、isChildOf 及动画姿态读取。不要直接将 Figura 部件表当成 ysm_model 的定位点接口。
- `player` 已有 getPos、getVelocity、getRot、isCrouching、getHeldItem 等快照查询。参考脚本的 user、isSneaking 和 getPose 需分别核对别名、姿态和未加载行为。
- 穿戴实例单独审查白名单。Core 已有 cosmetic_state:get/set，限制键值字节、总容量、条目数和标量类型。该表不负责控件、持久化或同步。cosmetic_controls 可沿用控件分工，cosmetic_animations 的事件订阅可复用动画通知。普通 Avatar 可用的接口不能据此向穿戴脚本开放。

## 后续补充顺序与核对方法

1. 先查绑定和已有测试。对同名函数比较冒号与点号、默认参数、返回值、错误和别名。优先核对 JSON 构造器、部件层级和定位点。
2. 对读游戏数据的函数，先列出所需快照字段、单位和缺失值语义。对写游戏状态的函数，Core 只验证产生的命令及其参数。
3. 对控件与事件，验证声明、脚本赋值和显式传入的事件，检查回调参数、次数与权限。未接入的宿主能力应明确报告不可用。
4. 新增绑定时分别复核普通和穿戴入口。Core 验收仅覆盖库内行为。

## 源码定位

- [参考注册表和穿戴白名单](../../refs/omni-morph/common/src/main/java/org/figuramc/figura/lua/FiguraAPIManager.java#L220) · [控件注册和开页](../../refs/omni-morph/common/src/main/java/top/aihmc/omnimorph/lua/api/avatar_controls/AvatarControlsAPI.java#L396) · [动作轮](../../refs/omni-morph/common/src/main/java/org/figuramc/figura/lua/api/action_wheel/ActionWheelAPI.java)。这些链接需要本地 refs 检出。
- [标准库](../../script-lua/src/main/java/dev/spm/core/lua/LuaStdLib.java) · [Figura 全局、事件、动画与命令](../../format-figura/src/main/java/dev/spm/core/format/figura/FiguraAvatarRuntime.java) · [向量与矩阵](../../format-figura/src/main/java/dev/spm/core/format/figura/FiguraVectorApi.java)
- [标准库测试](../../script-lua/src/test/java/dev/spm/core/lua/LuaStdLibExtensionsTest.java) · [Figura 扩展测试](../../format-figura/src/test/java/dev/spm/core/format/figura/FiguraRuntimeExtensionsTest.java)。本次仅审阅源码。
