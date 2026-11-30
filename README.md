# PassNote

一个完全离线的本地密码管理器。安卓和 Windows 共用一套代码，支持 WebDAV 同步。

**数据不上云、密码不明文、双端能同步。**

![密码库](docs/screenshots/vault.png)

<sub>截图里是演示数据，不是真实密码。</sub>

---

## 它是什么

PassNote 存在你设备上的**一个加密文件**里。主密码不进任何地方，
服务器上只有密文。同步走你自己的 WebDAV（群晖、Nextcloud、坚果云都行），
不经过任何第三方服务。

- **密码库** —— 标题、账号、密码、网址、备注，支持置顶和搜索
- **OTP** —— 内置 TOTP 生成器，支持扫码或手动输入密钥
- **双端** —— 安卓和 Windows，同一个加密格式
- **同步** —— WebDAV，带冲突检测和版本历史
- **生物识别** —— Windows Hello / 安卓指纹，解锁不用敲密码

---

## 界面

<table>
<tr>
<td width="50%">

**解锁**<br>
主密码，或者 Windows Hello / 安卓指纹

![解锁](docs/screenshots/unlock.png)

</td>
<td width="50%">

**密码库**<br>
搜索、一键复制账号或密码、宽屏自动两列

![密码库](docs/screenshots/vault.png)

</td>
</tr>
<tr>
<td width="50%">

**OTP**<br>
TOTP 实时刷新，剩余秒数可见，支持扫码导入

![OTP](docs/screenshots/otp.png)

</td>
<td width="50%">

**数据**<br>
导入导出、库备份、清除所有数据

![数据](docs/screenshots/data.png)

</td>
</tr>
</table>

### 设置

<img src="docs/screenshots/settings.png" width="62%" alt="设置">

<sub>截图里是演示数据，不是真实密码。</sub>

---

## 安全设计

**主密码 → Argon2id → KEK → 解开 DEK → DEK 解数据**

DEK（数据加密密钥）和主密码**解耦**。这样做的好处是：改主密码时
不用重新加密整个库，只换一层包装。

| 项目 | 参数 |
|---|---|
| 密钥派生 | Argon2id，64 MiB 内存 / 3 轮 / 并行度 4 |
| 数据加密 | AES-256-GCM（认证加密，篡改会被发现） |
| 随机数 | 每次加密独立 nonce |
| 密钥驻留 | 只在内存，用完显式擦除（**有边界，见下**） |
| 库大小上限 | 12 MiB（按「读入后约 5 份复制」算出峰值 60 MiB，低端安卓可承受） |

### 关于「用完显式擦除」的边界

这一条**不是绝对的**，如实写清楚：

- **KEK / DEK / Argon2 输出**：全程 `ByteArray` / `CharArray`，
  用完 `fill(0)`。主密码从 `CharArray` 直接编到 `ByteArray`
  （不经过 `String`），中间 `ByteBuffer` 也擦。
- **UI 层的密码输入框**：Compose `TextField` 只接受 `String`，
  那份副本**无法擦除**——`String` 不可变，GC 时机也不可控。
- **库文件的明文 JSON**：序列化结果是 `String`，同样无法擦除。

后两处要彻底解决需要重写序列化链路（流式编解码 + 全程 `ByteArray`），
当前版本没做。所以「用完显式擦除」对密钥成立，对**输入框和 JSON 的
中间副本不成立**。

（另：常被引用的「JIT 常量折叠 / 字符串驻留」对运行时生成的 `String`
并不成立——驻留只针对字面量和显式 `intern()`。真正的问题是
不可变 + GC 时机不可控这两条。）

**忘记主密码 = 数据永远打不开。** 这不是缺陷，是设计——没有后门，
也就没有「厂家帮你找回」的可能。

---

## 同步

同步不是「上传覆盖」，是**双向合并**：

1. 拉远端 → 比较版本号
2. 本地有没有远端没有的改动？远端有没有本地没有的？
3. 两边都改了同一条 → 生成**冲突副本**，标黄提示，由你决定留哪份
4. 合并结果推回远端

服务器上保留最近 5 个历史版本，误覆盖能找回来。

**服务器只存密文。** WebDAV 服务商能看到的是一个 178 字节起步的二进制文件。

<img src="docs/screenshots/sync-empty.png" width="62%" alt="同步设置">

<sub>同步是可选的。不配置也能完整使用，数据只存在本机。</sub>

---

## 怎么用

**Windows** —— 下载 `PassNote-1.0.0.msi`，双击安装（自带运行时，不用装 Java）

**安卓** —— 下载 `PassNote.apk`，允许「安装未知来源应用」后装

第一次打开会让你：
1. 读并同意 MIT 许可协议与免责声明
2. 设置主密码

**主密码请务必记牢，或者写在纸上收好。**

### 双端怎么同步（顺序很重要）

**每台设备建库时会各自生成一个随机 salt**，主密码相同也解不开对方的库。
所以不能让两端各建各的库——它们永远同步不到一起。

正确的顺序：

```
① 第一台设备：建库、加数据
② 第一台设备：设置 → 同步 → 填 WebDAV 地址/账号/密码 → 保存并同步
③ 第二台设备：设置 → 同步 → 填同样的 WebDAV 信息
④ 第二台设备：点「从远端接管」→ 输入**第一台的主密码**
```

第 ④ 步是「把远端那个库整个接过来」——包括它的 salt 和密钥。
接管之后两端才算同一个库，后续同步走正常合并。

> **如果你在第二台也建了库**，它会和远端冲突。
> 别慌：接管会先把本地旧库备份成 `vault.db.bak-时间戳`，
> 你可以在「设置 → 数据 → 库备份」里看到它们。

### 改主密码之后

改完会自动尝试对齐远端。如果提示「远端没对齐」，
说明对齐失败（比如网络不通），**手动点一次同步**即可。

不对齐的话，下次同步会报「主密码不一致」——因为远端还是旧密码加密的。

---

## 从源码构建

需要 **JDK 21** 和 **Android SDK**（compileSdk 35）。

### 先说明 Gradle

这个仓库**没有 `gradlew`**，用的是独立目录的 Gradle 8.13。
所以下面的命令都是 `./gradle-8.13/bin/gradle` ——如果你自己装了 gradle，
把这段换成 `gradle` 即可，或者先生成 wrapper（`gradle wrapper`）。

```bash
export JAVA_HOME="你的 JDK 21 路径"
export ANDROID_HOME="你的 Android SDK 路径"

# Windows 安装包（.msi）
./gradle-8.13/bin/gradle :desktop:packageMsi

# 安卓 APK（release，需要签名环境变量，见下）
./gradle-8.13/bin/gradle :android:assembleRelease

# 安卓 APK（debug，不需要签名）
./gradle-8.13/bin/gradle :android:assembleDebug

# 便携版（免安装，解压即用）
./gradle-8.13/bin/gradle :desktop:createDistributable
```

### 测试

```bash
./gradle-8.13/bin/gradle :core:test
```

**587 条**，覆盖加密、存储、合并、同步、OTP、i18n、剪贴板、CSV、时钟偏差、TLS 主机名。

> ⚠️ 跑测试时建议加 `--rerun-tasks`：
> 有几个测试读的是 `core` 模块**之外**的文件（跨模块守卫），
> Gradle 不知道那种依赖，不加参数会显示 `UP-TO-DATE` 直接跳过
> ——看着绿其实没跑。

### 安卓 release 签名

`assembleRelease` 需要三个环境变量（keystore 不在仓库里）：

```bash
export VAULT_KEYSTORE="你的 keystore 路径"
export VAULT_KEYSTORE_PASS="store 密码"
export VAULT_KEY_PASS="key 密码"
```

没有这些变量时 `assembleRelease` 会打出**未签名包**，不报错——注意看输出。

---

## 项目结构

```
core/      加密、存储、合并、同步、OTP —— 双端共用的全部逻辑
desktop/   Windows 界面（Compose Desktop）
android/   安卓界面（Compose + CameraX）
e2e/       端到端验证脚本（需要真实 WebDAV 服务器）
```

界面代码双端分开写，是因为两边的交互习惯差太多（右键菜单 vs 长按菜单、
窗口标题栏 vs 状态栏）。但**所有涉及安全和数据的逻辑都在 `core`**，
只有一份，改一次双端都生效。

---

## 已知限制

**功能上的**

- **没有自动填充** —— 安卓的 Autofill Service 需要系统级集成，还没做
- **主密码无法找回** —— 设计如此，零知识意味着没有任何后门
- **同步是手动触发** —— 不做后台自动同步，避免在你不注意时改动数据
- **备份只增不减** —— 每次接管生成一个 `.bak`，目前没有自动清理
  （「清除所有数据」会一并清掉）
- **只能导出不能导入** —— 支持 CSV / JSON 导出，但没有从别的密码管理器导入

**验证上的**

- **未经商业级安全审计** —— 个人项目，请自行评估风险
- **TLS「填指纹 + IP 直连自签证书」未做真机验证** ——
  代码用 `endpointIdentificationAlgorithm = null` 关主机名校验，
  但这一条在 JDK 21 上是否真生效，没能用自动化测试确认。
  如果你的 NAS 是自签证书且用 IP 直连，请先在小范围试一下

**平台差异上的**

- **安卓端「打开备份文件夹」是复制路径** ——
  Android 10 起不允许第三方应用浏览别的应用私有目录，
  所以这个按钮在安卓上是把路径写进剪贴板，不是真打开文件管理器

---

## 许可

MIT License，见了 [LICENSE](LICENSE)。

**重要免责声明**（完整版见软件内「关于 → 许可协议与免责声明」）：

1. **主密码无法找回。** 本软件不保存主密码，不上传任何数据。忘记即永久无法解密。
2. **数据安全由你自行负责。** 请自行做好备份。作者不对设备损坏、误操作、
   同步冲突或第三方服务故障造成的数据丢失承担责任。
3. **请自行评估风险。** 本项目未经商业级安全审计。
4. **第三方服务不受本软件控制。** WebDAV 服务器由你自行提供，其可用性、
   安全性与数据保留策略由服务提供方负责。

---

由 [黄小满](https://space.bilibili.com/5574396) 写，水星（Mercury）验收。
