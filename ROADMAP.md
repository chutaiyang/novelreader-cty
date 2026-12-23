# 路线图

工程：novelreader-cty · 包名：`app.maoyankanshu.novel.selfuse`

个人私有项目，无商店上架计划。本文档记录后续方向与硬约束，已落地内容见 [CHANGELOG.md](./CHANGELOG.md)。

## 硬约束（勿破）

| 项 | 约定 |
|----|------|
| `applicationId` | `app.maoyankanshu.novel.selfuse`（改动会丢失已有书库数据，勿改） |
| Intent `EXTRA_ID` | 恒为 `"book_id"` |
| 阅读进度 | 0…1000；存储 key / 文件格式改动必须带迁移 |
| 网络 | 不申请 INTERNET 权限，保持全程离线 |
| 密钥 | `keystore.properties` / `keystore/` / `local.properties` 永不提交 |
| 许可 | 代码含 GPL-3.0 成分（见 LICENSE）：纯私用不受约束；一旦对外分发 APK 或公开仓库，须履行 GPL 开源与声明义务 |
| 段落样式 | Compose ParagraphStyle 区间必须两两不相交（每段唯一样式，见 PageIndex.readerParagraphStyles） |

## 已完成

- 纯离线（无网络权限、无在线导入）
- 大 TXT 流式导入（512MiB，编码自动识别）
- 三级大纲 + 侧边栏 + 游标双向联动 + 侧车缓存
- 章节标题样式化、章节起新页开关
- 删除流程加固、崩溃日志捕获

## 后续方向

| 方向 | 说明 | 优先级 |
|------|------|--------|
| 文件窗口分页 | 超大书（数百 MB）不再全量内存解码，按窗口读取分页 | 高（遇到内存瓶颈时） |
| EPUB 原生目录 | 读取 EPUB nav/NCX 真实大纲，替代纯文本推断 | 中 |
| 手动大纲编辑 | 识别不出的书允许手动增删改章节节点 | 中 |
| 更多标题格式 | 按实际书籍样本扩展识别规则（如「1、」「【】」类），控制误报 | 按需 |
| 备份流式化 | ZIP 恢复目前全量入内存，超大书库恢复需流式落盘 | 低 |
| Compose UI 测试 | 关键阅读流程的仪器化测试（需设备/模拟器） | 低 |

## 明确不做

- 在线书城、书源抓取、账号云同步
- 广告 / 分析 SDK
- 对外分发（保持私有；若改变主意，先履行 GPL 义务）