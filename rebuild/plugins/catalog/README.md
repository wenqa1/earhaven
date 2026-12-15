# 扩展目录与安装状态机 · 离线参考实现

这是 `rebuild/docs/plugin-marketplace-v1.md` 的 **Python 标准库原型**，不连网、不接原生 App、不发布、不生成或验证真实签名，也不执行包内数据。`apply` 只改变内存中对应类别的选择，尚未绘制或接入播放页。没有磁盘保存、系统权限、更改音频或后台任务。

## 运行

在仓库根目录，和同级的 theme / player-layout 验证器一起运行：

```sh
python3 -B -m unittest discover -s rebuild/plugins/catalog -v
```

测试直接读取随源码提交的主题和播放布局示例，并调用同级宿主验证器；没有下载或账号。测试用受信字节名单来模拟验证接口的已授权结果，**该名单不是签名，也不是生产适配器**。

## 数据与签名边界

`Marketplace(Host(...), verifier=..., validators=...)` 是由受信宿主创建的对象。宿主自行从固定的已包装资源取得目录字节、分离签名信封和由 `resourceId` 映射的包字节，并在用户操作后交给该对象。`resourceId` 是无路径的标签，不是 URL。只认以下两种类别：

| 目录类别 / payloadFormat | 唯一能力 | 包验证 |
| --- | --- | --- |
| `theme / theme.v1` | `theme.apply` | `theme/validate_theme.py`，校验原生主题和对比度；目录 `payloadRevision` 必须为 null。 |
| `player_layout / player-layout.v1` | `layout.player` | `player-layout/validate_player_layout.py`，校验槽位和样式；目录 `payloadRevision` 必须与包的整数修订号相同。 |

这两个原型包保持自己的 `schemaVersion:1` 格式；RFC 中统一包清单是下一轮互操作设计，不在此重复实现。生产所需的 namespace / 审核记录 / 宿主版本 / 六语详情由**已受信目录**绑定，而不是从早期主题或布局包的内置标签获取。`bundled_validators` 只包装调用方已加载的这两份宿主校验函数。宿主绝不能根据包的属性导入代码。

- 目录根精确接受 `schema`、`sequence`、`releasedAt`、`targets`、`withdrawals`，schema 必须为 1。目标包括 `id/publisher/version/kind/payloadFormat/payloadRevision/requires/length/sha256/resourceId/hostContract/availability/localizations/review`。`publisher` 等于现有包 ID 除末段外的命名空间。版本为稳定三段数值；`hostContract` 是 `[min,maxExclusive)`，各平台分别比较 `build` 和 OS 门槛。无正式兼容性门槛、格式验证器或六语文本的条目不能当成已可用。
- `localizations` 必须精确含 `zh-Hans/zh-Hant/en-US/en-GB/ja/ko` 六项，每项 `name/summary`，缺项或恶意格式拒绝；已解析的宿主语言不可用时回落 `en-US`。`review` 为 `reviewId/reviewedAt/licenseId`；只有经外部签名策略认可的目录才被展示，字段本身不证明真实审查。
- 验证器提供 `verify(domainMessage: bytes, detachedEnvelope: bytes) -> bool`。先按长度上限读，再调用验证器，域为 `b"EARHAVEN-CATALOG-V1\n" + exactCatalogBytes`，然后才解析。缺少配置、非明确 `True`、异常都拒绝。生产的可信公钥、签名阈值、轮换与构建级信任策略必须由宿主单独实现/审计。目标 SHA‑256 用来校验经此策略授权的精确包字节，**不是签名替代品**。
- 撤回项精确含 `publisher/id/version/sha256`；后面三项可为 null。ID 为 null 表示整发布者撤回，且版本/摘要也必须为 null；指定版本与哈希时取交集。撤回一旦进入当前进程的可信状态，就不能靠后来快照忽略它。目录序号逆行、同序号改字节、已见目标降版、同一版本重新绑定包/能力/契约，都拒绝；已在本机的旧版才有明确回退路径。没有线上时钟检查或新鲜度承诺。
- 界限：目录 ≤512 KiB，信封 ≤16 KiB，单个现有 schema 包 ≤4 KiB（比 RFC 的最大框架更严），单份至多 64 条，每 ID 只一个目标，最多 256 个已记住的目标 ID 和 256 个撤回选择器。JSON 严格 UTF-8、唯一键、限深、仅整数数值；未知字段拒绝。最多 16 个安装槽，每个槽至多一个旧版本；不能从未知路径安装或运行任意包。暂不支持文件范围、网络、转码、下载、脚本及其他能力。

## 调用顺序

1. `set_catalog` 验证、解析并一次性换入完整目录；`entries()` 列出可用、更新、已安装、不兼容、缺少宿主验证器及撤回项。`installed_entries()` 另列当前已安装对象及启用状态。
2. `preview` 只验包并返回原始数据用于宿主的合成预览，不保存和播放。`install` 安装但不启用，`apply` 才为该类选择一项，`disable` 恢复内置默认。主题与播放布局各自独立。
3. `update` 必须明确调用，更高版包完整通过前不改已装状态、不丢上一个版本。当前启用的扩展成功更新后保留该选择，保持原来的启用/停用状态。`rollback` 只用已验证且未撤回的兼容旧包，不降目录水位、不恢复授权；未启用时仍不主动启用。`uninstall` 仅移除相应条目。
4. 一旦经验证的目录撤回当前包，`active(kind)` 回 `None`（宿主原版样式）。其他类别不动。如果明确回退到可用旧包，要求用户再主动启用。原型通过不可变快照提交，不写任何文件；异常不能半提交。单一序列化调用方为前提，不支持多个并发提交者。

原生接入前，尚需实现跨重启的原子持久化/水位保护、Release 公钥和签名验证、真实媒体原生渲染、局部更新回退持久化、权限文案以及实机验收。不要把这里的内存生命周期证据当成完整市场可用。
