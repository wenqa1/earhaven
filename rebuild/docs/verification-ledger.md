# 重构证据台账 · 基线 96224b9

这是截至 `96224b9` 的已核对证据，不代表后续每个提交或全部待办已通过。全量范围见[重做任务计划](rebuild-plan.md)，放行条件见[商业级交付标准](professional-release-plan.md)。

| 范围 | 提交 / 检查 | 验证过 | 仍须验证或补齐 |
| --- | --- | --- | --- |
| A03 | [`134843a`](https://github.com/wenqa1/earhaven/actions/runs/49272405579) | 双端合成数据迁移。 | 实际升级、授权与原位保留。 |
| C01 | [`753a083`](https://github.com/wenqa1/earhaven/actions/runs/49277483747) | 双端必检；iPhone 模拟器批量导入夹具。 | 真实系统文件选择器与重复文件。 |
| C02 | [`385f7e6`](https://github.com/wenqa1/earhaven/actions/runs/49281502636) | 双端必检；iPhone 模拟器读取合成音频元数据。 | 真实大库浏览、排序及其余元数据字段。 |
| C03 | [`f91046f`](https://github.com/wenqa1/earhaven/actions/runs/49284487420) | 双端必检；iPhone 模拟器冷启动保留合成歌单。 | 批量整理、歌单封面和空状态实测。 |
| B03 | [`6f390b2`](https://github.com/wenqa1/earhaven/actions/runs/49287941032) | 双端必检；iPhone 模拟器原生曲终停止和倒计时。 | 可输入分钟、队尾、淡出、熄屏。 |
| 根目录 | [`3cf6e42`](https://github.com/wenqa1/earhaven/actions/runs/49291051953) | 双端必检；继承的可选截图后来取消。 | 不等同于分发许可证明。 |
| B02 | [`785d1e4`](https://github.com/wenqa1/earhaven/actions/runs/49291943705) | 双端必检；iPhone 模拟器验证两首恢复、继续暂停。 | 真实续听、各模式和持久队列边界。 |
| C01 | [`d68f6a4`](https://github.com/wenqa1/earhaven/actions/runs/49295508481) | 双端必检；iOS 合成空间不足与恢复。 | 真实满盘和文件提供者取消。 |
| B05 | [`274d77f`](https://github.com/wenqa1/earhaven/actions/runs/49296330820) | Android 必检；iOS 补跑后原生解析、存储、模拟器构建通过。 | 真实文件选择、播放同步与读屏。 |
| C03 | [`0786e54`](https://github.com/wenqa1/earhaven/actions/runs/49301259822) | 双端必检；Android 8 项歌单存储回归。 | 真实预览排序和确认删除操作。 |
| C01 | [`96224b9`](https://github.com/wenqa1/earhaven/actions/runs/49307485280) | 双端必检；Android 9 项曲库与 3 项目录筛选回归。 | 真实 SAF、重启重选、库容量上限。 |

## 如何记账

后续播放、视频与多语言验收见[首发证据与复测模板](first-release-evidence.md)；本页表格仅保留原始提交的历史结论。

- **双端必检**：Android Debug 打包、单测、Lint、包内声明，以及 iOS 原生检查、模拟器构建及包内声明。绿色必检不等于已成功录图，不等于真的听到声音，更不等于真机通过。
- **模拟器**：写明是合成文件还是经系统入口操作；截图要和所测提交匹配。可选截图失败、取消或未生成就单列，不能以旧图代替。
- **真机**：记录构建摘要、设备、系统、语言和用例，区分通过、失败、被阻断或未测。真实服务只用明确获准的受限场景；不要在日志附带服务地址、凭据或私人曲目。
- **未放行**：没有真机/服务、签名分发、升级回滚及许可隐私的完整证据。只在重构分支继续，不因以上条目通过而自动提合并、打正式包或发布。
