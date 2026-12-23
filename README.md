# novelreader-cty · 个人离线阅读器

纯本地、纯离线、无账号、无广告的 Android 阅读器，专注把大体积 TXT 读舒服。Kotlin + Jetpack Compose + Material 3。

**个人私有项目，仅供本人使用。**

| | |
|:--|:--|
| **包名** | `app.maoyankanshu.novel.selfuse` |
| **技术栈** | Kotlin · Jetpack Compose · Material 3 · minSdk 23 · targetSdk 36 |

## 功能

### 导入与书库
- 本地 **TXT / EPUB** 导入：系统文件选择器（SAF）、浏览器下载后「分享 / 用其他应用打开」导入
- **大文件流式导入**：TXT 上限 512MiB，边读边转码落盘（自动识别 UTF-8 / GB18030 / UTF-16 / UTF-32 / BOM），导入过程内存占用恒定
- 书架：筛选（在读/未读/已读完）、排序、按作者分组、置顶、继续阅读
- 书籍详情：编辑书名作者、单书 TXT 导出、删除
- 书库 ZIP 备份 / 恢复（换机迁移）

### 大纲与阅读
- **层级大纲侧边栏**：自动从正文标题行识别「卷/部/篇 → 章/回 → 节」三级大纲，左侧抽屉全高展示；点章节即跳转，卷级可折叠展开
- 大纲快拖游标与列表**双向联动**
- 大纲索引侧车缓存（`books/{id}.toc`），大书打开不再全文重扫
- **章节标题样式化**：标题独立成段、加粗居中
- **章节起新页**开关（外观设置，默认关）
- Compose 阅读器：一屏一页、点按分区翻页、滑动翻页、进度滑条、目录、书签、书内查找
- 纸张主题（9 种）、字号、行高、页边距、段首缩进、自定义字体、音量键翻页、自动翻页
- 系统 TTS 连续朗读：引擎/声音/语速管理，朗读段落跟读高亮
- 阅读概览：今日 / 近7天 / 近30天时长与柱图

### 其他
- 全程离线，不申请网络权限
- 崩溃日志捕获：异常堆栈落盘，下次启动弹窗展示

## 截图

| 书架 | 导入书籍 |
|:---:|:---:|
| ![书架](docs/screenshots/01-shelf.png) | ![导入书籍](docs/screenshots/02-store.png) |

| 阅读正文 | 阅读菜单 |
|:---:|:---:|
| ![阅读正文](docs/screenshots/05-reader.png) | ![阅读菜单](docs/screenshots/06-reader-chrome.png) |

## 构建与测试

环境要求：JDK 17、Android SDK 36、Gradle 8.9（仓库内 Wrapper）。

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew :app:testDebugUnitTest :app:assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

单元测试为纯 JVM（390 用例），覆盖导入转码、章节识别与误报排除、大纲树、分页数学、段落样式约束、存储热路径等。

Release 签名仅使用本地 keystore；请勿提交 `keystore.properties`、`keystore/`、`local.properties`。

## 项目结构

```text
app/src/main/java/app/maoyankanshu/novel/selfuse/
├── MainActivity.kt                  # Compose 主壳（含崩溃日志弹窗）
├── SearchActivity.kt                # 本地搜索 + SAF/分享导入（流式）
├── BookDetailActivity.kt            # 书籍详情、导出、删除
├── ReaderActivity.kt                # 阅读器宿主（大书首窗口秒开）
├── LocalBookImport.kt               # 导入：全文解码 + 流式转码双通道
├── LibraryStore.java                # 书库：私有目录 UTF-8 文件 + 元数据
├── CrashCapture.kt                  # 崩溃堆栈捕获
├── ui/reader/
│   ├── ReaderScreen.kt              # 阅读页：分页渲染、大纲侧边栏、TTS、外观
│   ├── ChapterIndex.kt              # 三级标题识别 + 大纲树 + 阅读单元导航
│   ├── ChapterIndexStore.kt         # 大纲侧车缓存（内容签名失效）
│   ├── PageIndex.kt                 # 分页数学、标题感知换行、段落样式合并
│   └── ...                          # 主题/书签/TTS/翻页动效等
└── ui/screens/                      # 书架、导入、我的（统计/设置/备份）
```

## 已知限制

- 超大书（>20 万字）使用虚拟近似分页，阅读窗口内局部精确测量；「章节起新页」在窗口外为近似生效
- 阅读器全量内存解码（配合 largeHeap），数百 MB 级 TXT 打开仍可能吃紧
- EPUB 有 32MiB 解压防护
- 章节识别为纯规则（数字序号 + 标题行），与标题同构的正文行无法语义区分

## 隐私

不申请网络权限，全程离线：书籍、进度、书签、统计只存于应用私有目录；无账号、无广告、无分析 SDK。详见 [PRIVACY.md](./PRIVACY.md)。

## 文档

- [PRIVACY.md](./PRIVACY.md) — 离线隐私说明
- [CHANGELOG.md](./CHANGELOG.md) — 变更记录
- [ROADMAP.md](./ROADMAP.md) — 后续方向