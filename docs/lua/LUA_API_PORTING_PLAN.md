# Omni Morph Lua API 移植计划书

状态为待实施。依据 [Lua API 分工与补充指南](LUA_API_BOUNDARIES.md)，文档提交 afe05da，代码基线 omm-extra-lua 8fd2caf，参考 refs/omni-morph 261e0b40。仅实施 spm-core 的 Lua API。M0 至 M4 按序推进，M5 按复用需求决定是否实施。

## 目标与交付边界

让同一份模型脚本在无 Minecraft 的 Java 环境中完成数据处理、模型查询和动画计算。宿主只作为数据来源和命令消费者。所有阶段均可在无 Minecraft 环境下验收。第一批交付到 M2，目标脚本能从 JSON 读取部件名，查找部件与定位点，并对已有动画采样。控件和联网均不作为第一批依赖。

按脚本调用判定完成度。普通 Avatar 注册表共 28 项，14 项已有同名入口，14 项未注册。models、player、user、独立全局函数与穿戴白名单另计。以下四类状态分别记录。

| 状态 | 判据 |
| --- | --- |
| 已验证 | 指定签名、返回值、错误和适用环境均有通过记录 |
| 部分支持 | 已绑定，仍有签名、别名、行为或环境差异 |
| 待移植 | 有明确脚本需求和参考行为，尚未绑定 |
| 宿主专属 | 由模组注册或执行，Core 不伪造成功结果 |

## M0　冻结函数清单与参考行为

先查参考端 FiguraAPIManager.API_GETTERS、FiguraLuaRuntime、Avatar 注入点及穿戴白名单，再查 Core 的 LuaStdLib、FiguraVectorApi 和 FiguraAvatarRuntime。按当前提交复核，避免复用旧报告中的缺失判断。

- 为每个拟移植调用记录脚本来源、普通或穿戴环境、完整调用形式、参数类型和单位、缺省值、返回个数、错误、权限及对应测试。区分冒号与点号、驼峰与下划线别名。
- 使用获准来源的最小脚本记录参考输出。对照现有 LuaStdLibExtensionsTest 和 FiguraRuntimeExtensionsTest。已通过的行为只保留回归用例，差异先写能复现的失败用例。
- 已有 math.map、shortAngle、lerpAngle、向量矩阵运算、loadstring、listFiles、events、Animation:sample 和 cosmetic_state:get/set 进入回归清单。只在证实差异后修改。

验收要求为注册表 28 项逐一有归属，额外入口单列。M1、M2 每个目标函数都有参考调用和期望结果。来源或行为未确认的条目单列，不能凭名称推定等价。

## M1　JSON 构造和序列化

依赖 M0。落点为 script-lua 的 LuaStdLib、LuaJson 与 LuaStdLibExtensionsTest。

1. 核对 json:newArray、newObject、newBuilder 及构造器返回对象的 build、serialize、deserialize。先完成容器类型，再补实际使用的构造选项。
2. 复用现有 parseJson、toJson 和 json.isSerializable 的预算与错误处理。对空数组、空对象、嵌套、空值、混合键和非有限数值分别记录参考结果。
3. 用例覆盖循环表、超深输入与预算耗尽。失败后不得发布部分结果。

验收要求为显式空数组与空对象可区分，构造器和直接调用通过各自参考用例，已有序列化路径无回归。

## M2　部件、定位点与动画采样

依赖 M0，联合验收使用 M1。落点为 format-figura 的 FiguraAvatarRuntime、FiguraAnimationSupport 和对应测试。先检查现有模型数据是否保留父子索引和定位点。

- 先做 models 部件的 getParent、getChildren、isChildOf，再按参考签名补 getAnimPos、getAnimRot、getAnimScale。确认根部件、重复名称、子节点顺序和返回对象身份。
- 分开实现 ysm_model 的 getPart、getParts、getRootParts、getLocator、getLocators。明确模型局部空间、父级变换、角度与长度单位。实体和相机空间由模组提供。
- 以包含两级骨骼、同名子部件、一个定位点和已知关键帧的最小模型验证。用 Animation:sample 核对 pos、rot、scale、driven，检查采样前后播放时间不变。缺失名称和越界时间按参考行为处理。

验收要求为第一批目标脚本在纯 Java 环境通过，分别记录层级、定位点与采样结果。若解析阶段未保留必要数据，列出受影响格式、缺失字段、最小变更和不补的影响，取得范围批准后再改解析器。

## M3　动画、动作状态与事件

依赖 M2。优先复用现有 animations、events 和 dispatchEvent。

- 核对 getAnimations、getPlaying、stopAll、setPlaying、getPlayState 与命名回调移除。按脚本需求补 cosmetic_animations:onEvent、getEventError 和页面切换语义。
- ysm_actions 的 getActions、getAction、isActive、time 先做只读查询。trigger、stop 仅验证本地播放状态。
- evalMolang、变量访问先限定在已支持的表达式和实例变量。需要世界数据的查询转入 M4，禁止绕开预算。

验收要求为固定时间轴上的回调顺序、次数、参数、移除效果和错误可追溯。普通实例与穿戴实例互不泄漏。KEY_PRESS 等事件通过 dispatchEvent 显式传入，验证参数与回调顺序。

## M4　只读快照与效果命令

依赖 M3。在 format-figura 的 FiguraAvatarRuntime 及其测试中复用 HostSnapshot、EffectCommand 和 FiguraFrame。仅为 M0 已确认的缺口扩展接口，保持原有构造方式可用。

| 调用范围 | Core 工作 | 验收用例 |
| --- | --- | --- |
| player、user、world、client、avatar、ysm_display | 明确快照字段、单位、坐标系、别名和缺值语义 | 用两组不同快照验证读取时点、未加载状态及 isSneaking 与 isCrouching 的差异 |
| vanilla_model、renderer、host | 输出部件姿态及渲染、动作栏命令 | 核对部件身份、参数、顺序和帧间隔离 |
| sounds、particles | 复用播放、停止和粒子命令 | 核对资源 ID、坐标及错误路径，失败批次不发布部分结果 |
| events、pings | 仅检查库内处理器注册及已有分发路径 | 验证实例隔离、回调参数与预算，禁止隐式网络访问 |

验收要求为输入快照不可被脚本修改，已发布帧不随下一帧变化。缺失能力按参考契约返回或报错，不伪造外部操作成功。

## M5　可选的控件定义与状态

仅当 M0 找到需要在无界面环境执行控件声明的脚本，并确认跨宿主复用需求时启动。否则记录 SKIPPED 及原因，M4 即为本轮终点。依赖 M3 的回调与实例隔离能力。

1. 以 newSlider 为最小用例，记录 ID、类型、范围和默认值。验证 get、set、reset、onChange 的正常赋值、越界、重复赋值和回调重入行为。
2. 根据已确认的调用清单补 newToggle、newEnum、newColor、newText、newNumber 和 getControls。页面只保留声明数据，集合返回不可变快照。
3. 分别核对 avatar_controls 和 cosmetic_controls 的可见范围，验证同名控件在不同实例之间互不影响。脚本赋值与外部显式传值共用校验规则。

验收以纯 Java 中加载声明、读取默认值、更新值和记录回调为限。现有 cosmetic_state 的标量存储不能直接替代控件定义。

## 范围外事项

界面绘制、openPage、焦点和输入拦截、按键绑定、动作轮交互、世界数据采集、GPU 上传、实际音频与粒子效果、文件系统访问、持久化、网络传输及身份授权均归宿主。它们不进入本计划的开发清单、测试门槛或待验列表。内存缓冲与 CPU 图像处理暂缓。

## 各阶段验证与交付

- JDK 25 编译，Java API 保持 --release 17。先复现差异，再最小实现并回归。M1 运行 :script-lua:test，M2 起运行 :format-figura:test，使用 --tests 选择已审查的功能方法。前台执行并将输出写入 build.log，检查退出码。
- 纯 Java 路径必须独立通过。涉及原生计算时另验 Windows 原生路径，记录两条路径的结果。生命周期测试统一记为 SKIPPED (Prohibited by user policy)。
- 核对不可变快照、实例隔离、脚本预算和失败输出。使用 PASS、FAIL、MANUAL/PENDING、SKIPPED 记录结果。未执行的人工检查不阻塞自动交付。
- 每阶段通过自动检查后更新本计划和根目录交接，审查 git status、git diff、git diff --check，单独提交、推送并核实远端，再进入下一阶段。

## 执行记录模板

| 阶段 | 函数与脚本 | 参考结果 | Java 实测 | 原生路径 | 差异与下一步 | 提交及日志 |
| --- | --- | --- | --- | --- | --- | --- |
| M0 | JSON 空容器 | 待采集 | 未执行 | 不涉及 | 核对 newArray 与 newObject 的序列化输出 | 待填 |
