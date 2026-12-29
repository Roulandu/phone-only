# phone-only

面向 Android 的端侧大模型 Agent。当前可做离线文本推理及指定计算器操作，默认无出站，连接策略可枚举、可关闭、可核验。

English: a fully on-device Android GUI agent. No cloud inference, no telemetry, no update check by default.

[![持续集成](https://github.com/Roulandu/phone-only/actions/workflows/ci.yml/badge.svg)](https://github.com/Roulandu/phone-only/actions/workflows/ci.yml)
[![许可证 Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

## 当前状态

**M2 系统计算器开发验证**。保留 [M1 离线文本推理](00-项目文档/08-变更与治理/02-验证记录/2026-12-29-001-真机离线推理.md)。首个 GUI 场景限荣耀 MLA-W09 的系统计算器，见[验证记录](00-项目文档/08-变更与治理/02-验证记录/2026-12-29-002-计算器闭环.md)。

### 构建与试用

准备 JDK 21、Python 3.11+、PowerShell 7、Git，设置 ANDROID_HOME。SDK 需要 platform 36、Build Tools 35.0.0、NDK 27.0.12077973、CMake 3.22.1 和 adb。首次构建需在开发机获取依赖及固定版本的 llama.cpp。已有对应干净检出可设置 PHONE_ONLY_LLAMA。应用内不下载模型。

从官方文件页选择 [0.5B](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/blob/main/qwen2.5-0.5b-instruct-q4_k_m.gguf) 或 [1.5B](https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/blob/main/qwen2.5-1.5b-instruct-q4_k_m.gguf)，将原名文件放在仓库外的目录。连接已授权的 USB 设备，替换下面的设备号和模型目录。

```powershell
pwsh scripts/verify.ps1 all
adb -s SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
python scripts/device.py --serial SERIAL --model 0.5B --import-dir D:/weights
adb -s SERIAL shell am start com.phoneonly/.MainActivity
```

在应用中选择模型并检查预算，输入问题后开始生成。导入时先写入仅 shell 可读的临时目录，复制到应用私有目录并删除临时文件，校验 SHA-256 后才启用。再次安装相同签名的调试包可保留模型。卸载应用会清除私有目录。

基准测试另加 `--mode baseline --rounds 5`，需要无 SIM 设备。每轮暂时关闭 Wi-Fi 并启用飞行模式，完成后恢复。保持 USB 在线，不在主力通讯设备上运行。采样数据仅保存在本地 `reports/device/`。每款 5 轮含至少 40 分钟冷却。

### 系统计算器

当前推荐 1.5B。MLA-W09 上固定五道单数字乘法，1.5B 在五步内正确提交 5/5，0.5B 因界面变化不符合预期中止 5/5。成绩仅覆盖下列场景。

1. 开启系统通知，在「无障碍 → 已下载的服务」手动启用 Phone Only · 计算器。授权仅用于计算任务，关闭服务将停止执行。系统若限制侧载服务，保持停用直至用户自行确认。
2. 选择已侧载的 1.5B 或 0.5B，输入两个 1 至 9 的数字相乘，例如 7×8。确认可以清除当前算式后启动。前台服务只对指定计算器按键发出点击，用户可在通知栏停止。任务中切换应用或修改屏幕可能使任务中止。
3. 程序读取当步节点，不请求截图。目标为四次按键加一次提交。预览、超步和提前提交均不能通过。仅加密保存最近一次任务的模型、步数及状态，可清除或确认后导出密文。密钥只在当前安装内有效。

调试包支持 USB 测试。运行前保持解锁和目标应用可用，勿操作平板。脚本会临时启用飞行模式和关闭 Wi-Fi，轮后恢复。正式测试要求干净候选，10 轮共至少 90 分钟冷却。

```powershell
python -B scripts/calculator.py --serial SERIAL
python -B scripts/calculator.py --serial SERIAL --formal
python -B scripts/calculator_report.py (git rev-parse HEAD)
```

复核旧候选时传入对应完整提交号和 `--apk` 指定当时的 APK。正式组必须完整且唯一。单独执行 `python -B scripts/thermal.py --serial SERIAL` 可采集连续温控样本，使用 7×8，每次独立限制五步，最多 20 次，轮间不冷却。测试期间计算器保持前台，飞行模式开启且 Wi-Fi 关闭。系统热状态达到 2 或电池达到 40 °C 会停止追加任务并返回失败。仅完整组可用同一复核命令加 `--thermal` 统计。

### 通用操作 · 离线资料卡

MLA-W09 上两款模型各完成 5/5，均为 4 步。1.5B 继续作为主力，0.5B 作为对照。该结果只覆盖以下两种受控布局。

使用同一个无障碍服务。任务只在用户启动后操作本应用的资料页或指定的计算器。选择 1.5B 和目标资料卡，点击「查找」。输入筛选会从本地列表打开详情，返回摘要后读出编号。滚动查找会向上滚动一页，点击目标后等待模拟加载，再读回编号。使用「停止并返回」或通知栏停止。离开资料页会中止任务。

资料来自应用内置的九张演示卡片。仅使用节点输入、控件滚动与页面内返回。未开放跨应用自由操作或全局手势。测试入口只接收内置目标和两种模式。每次最多五步，提交和重试均计入。1.5B 为主力，0.5B 同序对照。

```powershell
python -B scripts/catalog.py --serial SERIAL --mode search
python -B scripts/catalog.py --serial SERIAL --mode browse
python -B scripts/catalog.py --serial SERIAL --formal
python -B scripts/catalog.py --summarize (git rev-parse HEAD)
```

正式组 10 轮，轮间等待至少 10 分钟。保持 USB 在线、无 SIM、平板解锁，测试期间勿手动操作。每轮临时开启飞行模式并关闭 Wi-Fi，结束后恢复。汇总时需保留对应本地 APK 与完整一组证据。详见[通用操作验证记录](00-项目文档/08-变更与治理/02-验证记录/2026-12-29-004-通用界面操作.md)。

## 为什么做这个

Agent 类应用能碰到的是你的**整个手机**：聊天记录、相册、银行 App 界面。云端方案对这个永远给不出硬承诺 —— 这是端侧唯一可信的差异化。

时机成立的原因：推理引擎（llama.cpp，MIT）、NPU 路线（MNN，Apache-2.0）、端侧 agent 形态（参考 Mika，Apache-2.0）三块拼图都已成熟且许可开放，但「完全离线的手机 agent」目前没有拿得出手的成品。

三条硬约束我们不回避：

1. **短板是模型能力，不是速度**：端侧 2–4B VLM 的 GUI 定位与多步规划成功率有限，靠收窄动作空间 + 语法约束解码 + 步后校验弥补。
2. **预算按 KV cache 算，不是按权重算**：3B Q4 权重约 2GB，但 15 步任务的上下文能轻松涨到 16–32k，先把 8GB 内存手机逼爆。
3. **功耗决定形态**：每步 5–15 秒、连续满载触发温控降频 → 不做实时交互，采用「背景屏慢工出细活 + 完成通知」。

详见 [项目概述](00-项目文档/01-项目与需求/01-项目概述.md) 与 [总体架构](00-项目文档/02-架构设计/01-总体架构.md)。

## 隐私主张的边界

我们不说「绝对不联网」，因为那种说法不可审计。立场是：**全部出站行为可枚举、可关闭、可核验**，默认策略为 deny。

- 默认无任何出站连接，更新检查默认关闭（同类项目多默认开启，本项目明确反转）。
- 模型权重只通过侧载提供。M1 主变体不声明网络权限。
- 需要网络的能力（浏览网页、云端语音识别）在离线模式**显式禁用并标注原因**，不静默失败。
- M2 只读取计算器窗口的必要节点。正式报告只登记脱敏指标和摘要。
- 已登记的攻击面：端侧权重可被反向提取（LLMXray 类攻击）。这一层无法根治，见[零出网与隐私自证设计](00-项目文档/02-架构设计/04-零出网与隐私自证设计.md)第 4 节。

## 路线图

| 里程碑 | 目标 | 可观察完成条件 |
|---|---|---|
| M0 | 立项与地基 | 公开仓库、文档树、ADR、模块清单、统一验证入口、CI 首跑通过 |
| M1 | 端侧推理跑通 | 可编译 APK；加载 GGUF 流式出 token；零出网自证检查生效 |
| M2（当前） | GUI agent 闭环 | 无障碍感知 → 六原语动作 → 步后校验 → 重规划，跑通 5 步内任务；产出真机延迟与内存峰值实测 |
| M3 | NPU 与预算优化 | MNN + QNN 按同一契约接入；KV 量化与分层缓存；功耗档位 |

## 仓库结构

```text
00-项目文档/          编号中文文档体系（需求、架构、规范、测试、发布、变更治理）
modules.json          机器可读模块清单，CI 门禁 GATE-MOD-001 的事实源
scripts/verify.ps1    统一验证入口，本地 hooks 与 CI 复用同一实现
.githooks/            提交前预检与提交信息校验
.github/workflows/    不依赖 PR 的 CI 门禁
LICENSE / NOTICE      Apache-2.0 与上游来源声明
```

## 开发入口

要求 PowerShell 7（Windows 可用 `winget install --id Microsoft.PowerShell --scope user`；GitHub Actions `ubuntu-latest` 预装）。

```powershell
pwsh scripts/verify.ps1 all        # 全部规范门禁
pwsh scripts/verify.ps1 selftest   # 证明门禁真的有判别力
pwsh scripts/verify.ps1 precheck   # 提交前按暂存差异算出适用检查
pwsh .githooks/install.ps1         # 安装 Git hooks
```

规则、禁止事项与必跑命令见 [AGENTS.md](AGENTS.md)；开工前请先读 [文档导航](00-项目文档/00-文档导航.md)。

## 目标设备

主力档位 12GB+ 内存的 Android 旗舰（Android 15+ 优先）；8GB 中端机只能跑 1–2B 模型的短任务。最低 API 28，具体档位与限制见[平台能力与支持范围](00-项目文档/01-项目与需求/04-平台能力与支持范围.md)。

## 许可证

Apache-2.0，见 [LICENSE](LICENSE)。上游与参考项目的来源声明见 [NOTICE](NOTICE)。本仓库不含任何模型权重，模型资产受各自上游许可约束。
