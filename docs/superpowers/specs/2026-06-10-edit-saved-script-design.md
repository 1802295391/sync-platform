# 录制后编辑已保存脚本 — 设计文档

日期: 2026-06-10
状态: 已批准设计,待写实现计划

## 背景与目标

录制回放平台目前的脚本编辑能力只存在于**录制阶段**:RecordView 在保存前的内存态 `recordedSteps` 上可以切 OCR/坐标、删断言。脚本一旦保存(`POST /api/replay/scripts`),就只剩只读——ReplayView 的"查看步骤"是纯只读 timeline,后端没有任何修改/单步增删/重排接口。

本功能(扩展路线图 #1)让**已保存脚本**也能被编辑。

### v1 范围

经确认,v1 只做两类操作:

- **编辑步骤参数**
- **删除单步**

**不做**:重排步骤、插入新步骤、编辑坐标(坐标类字段 v1 锁定只读)。

## 数据模型现状(无需改动)

- `ReplayScript`(表 `replay_scripts`):`id` / `name` / `deviceUdid` / `createdAt`。
- `ReplayStep`(表 `replay_steps`):一对多挂在 script 下,`stepOrder` 排序,`ON DELETE CASCADE`。字段:`type` / `textTarget` / `imageTpl`(MEDIUMTEXT base64) / `hintX,hintY` / `x2,y2` / `durationMs` / `keyCode` / `inputText` / `assertTexts`(JSON 字符串)。

模型无需新增字段。

## 可编辑能力矩阵

| 步骤类型 | v1 可编辑字段 | 可删 |
|---|---|---|
| TAP_TEXT | OCR 目标文本 `textTarget` | ✓ |
| TAP_IMAGE | 无(坐标锁定、模板不改) | ✓ |
| SWIPE | 时长 `durationMs` | ✓ |
| LONG_PRESS | 时长 `durationMs` | ✓ |
| WAIT | 等待秒数(= `durationMs/1000`) | ✓ |
| KEY_EVENT | 按键 `keyCode`(下拉:音量+ 24 / 音量- 25 / HOME 3 / 返回 4 / 菜单 82) | ✓ |
| INPUT_EVENT | 输入文本 `inputText`(仅英文/数字/符号) | ✓ |
| ASSERT | 断言文本 `assertTexts`(标签增删) | ✓ |

坐标字段 `hintX/hintY/x2/y2` 在 v1 一律只读,不提供编辑入口。

## 后端设计

### 接口

新增 `PUT /api/replay/scripts/{id}`,请求体携带脚本名 + **编辑后的完整步骤列表**。一个接口同时覆盖"编辑参数"和"删除步骤":删除即列表里少了那一步,改参数即字段变了。逻辑与现有 `createScript` 高度一致。

请求体复用创建路径的形状,`StepDto` 新增一个可空字段 `Long id`:
- 创建路径(`POST`)忽略 `id`;
- 编辑路径(`PUT`)用 `id` 对齐数据库中的旧步骤,以保留被查询接口剔除的大字段 `imageTpl`。

### Service: `ReplayService.updateScript(id, req)`,`@Transactional`

1. 校验脚本存在(不存在 → 404)。
2. 读出该脚本现有步骤,建 `Map<Long stepId, String imageTpl>`。
3. 删光该脚本的全部步骤。
4. 按提交列表顺序重建步骤,`stepOrder` = 列表下标。
5. 重建每一步时:若该步带 `id` 且前端未回传 `imageTpl`,则从 map 中按 `id` 取回旧 `imageTpl` 补上——**保证 TAP_IMAGE 模板不丢**。
6. 同步更新脚本 `name`。

采用"删光重建"而非逐行 diff:实现最简,且前端保存后会重新拉取,新分配的 step id 对前端无影响。imageTpl 通过步骤 id 映射保留。

## 前端设计

### API

`sync-frontend/src/api/replay.ts` 新增 `updateScript(id, req)` → `PUT /replay/scripts/{id}`。

### ReplayView 编辑弹窗

复用现有"查看步骤"弹窗,从只读 timeline 改为可编辑表单:

- 每步按类型渲染上表对应的可编辑控件 + 一个删除按钮。
- `assertTexts`:后端返回的是 JSON 字符串,弹窗内解析成数组编辑(标签增删),提交时按创建路径同款回传为 `List<String>`。
- KEY_EVENT 用下拉选已知 5 键,而非裸数字输入。
- 底部"保存"按钮:构造 payload(当前列表去掉已删步、带上各步 `id` 与编辑后字段)→ 调 `updateScript` → 成功后重新拉取步骤刷新 → 关闭弹窗。

## 边界与错误处理

- **删到只剩 0 步时禁止保存**,提示"至少保留一步";空脚本无回放意义。
- INPUT_EVENT 文本沿用"仅英文/数字/符号"的输入提示(`adb shell input text` 不支持中文)。
- 回放进行中的并发编辑不在 v1 处理范围。
- `PUT` 一个不存在的 script id → 404。

## 测试

- **后端**:`ReplayService.updateScript` 的测试,覆盖:
  - 保留 TAP_IMAGE 的 `imageTpl`(前端不回传时按 id 取回);
  - 删除某步后剩余步骤 `stepOrder` 连续重排;
  - 编辑字段(textTarget / durationMs / keyCode / inputText / assertTexts)生效;
  - PUT 不存在的 script → 404。
- **前端**:按项目惯例在浏览器手测——编辑文本/时长/等待/输入/按键/断言、删步、保存后刷新、删到 0 步被拦。

## 不在本期范围(后续可做)

- 重排步骤(拖拽)、在中间插入新步骤(尤其需连真机取坐标的 TAP/SWIPE)。
- 截图上点选重新取坐标。
- 编辑脚本名以外的元信息。
