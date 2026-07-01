# 失败根因 AI 诊断 设计文档

> 日期:2026-06-23
> 状态:已评审通过,待实现

## 1. 目标与价值定位

回放用例失败时,自动给出**根因分类 + 置信度 + 解释 + 建议**,核心价值是把失败**分流**为两类:

- **环境失败 (ENV)** —— 弹窗拦截、App 崩溃、网络错误、跳错页面等。不是用例本身的问题,重跑或修环境即可。
- **真实用例失败 (REAL)** —— 目标元素真的不存在了、断言真的不匹配。需要人工介入改用例或确认是被测应用的 bug。

当前痛点:一批回放跑完后,人要逐条点开失败步骤、看截图、猜是"环境抖动"还是"用例该改了"。诊断功能把这个判断前移并量化,**让人优先看 REAL 桶、忽略可重跑的 ENV 桶**。

**明确不做:** 不自动改用例、不自动重跑、不下"这是不是被测应用 bug"的最终结论(那需要业务知识,模型给不出可靠判断)。诊断只做归类与提示,决策权留给人。

配套一个**评估闭环**:人工标注每条失败的真实根因,系统算诊断准确率 + 混淆矩阵,量化模型好坏、支撑后续换真实多模态模型时的对比。

## 2. 根因分类法 (Taxonomy)

7 个类别,归入 3 个桶:

| 桶 | 类别 | 含义 |
|---|---|---|
| ENV | `APP_CRASH` | 被测 App 闪退/无响应,截图为桌面或崩溃弹窗 |
| ENV | `POPUP_INTERCEPT` | 系统/应用弹窗(权限、更新、广告)挡住了目标 |
| ENV | `NETWORK_ERROR` | 网络异常提示(无网络、加载失败、超时) |
| ENV | `WRONG_PAGE` | 跳到了非预期页面(被踢登录、跳到首页等) |
| REAL | `TARGET_MISSING` | 目标元素/文字在当前页确实不存在 |
| REAL | `ASSERTION_MISMATCH` | 断言期望的文字未出现,但页面是对的 |
| UNKNOWN | `UNKNOWN` | 证据不足或置信度过低,不下结论 |

诊断结果结构:

```
DiagnosisResult {
  category    : DiagnosisCategory   // 上表枚举
  bucket      : ENV | REAL | UNKNOWN  // 由 category 派生
  confidence  : double  (0~1)
  explanation : String  // 为什么这么判断(给人看的依据)
  suggestion  : String  // 建议动作(重跑 / 改用例 / 修环境)
}
```

置信度低于阈值(默认 0.5)一律归 `UNKNOWN`,宁可不报也不误报。

## 3. 组件与分层

### 3.1 sync-core(领域 + Provider)

新增可插拔诊断接口与领域对象:

- `DiagnosisProvider`(接口):`DiagnosisResult diagnose(FailureContext ctx)`。
- `FailureContext`(值对象):失败步骤(动作类型 + 目标文字)、异常消息、失败截图 base64、整屏 OCR 文字列表、前序若干步骤摘要。
- `DiagnosisResult` / `DiagnosisCategory`(枚举,自带 `bucket()`)。
- `RuleDiagnosisProvider`(v1 默认实现):**基于规则,不是随机**。读 OCR 文字 + 异常类型 + 期望文字做匹配:
  - OCR 命中"无网络/网络异常/加载失败" → `NETWORK_ERROR`。
  - OCR 命中弹窗关键词(允许/同意/稍后/立即更新/广告)且目标不在 → `POPUP_INTERCEPT`。
  - 异常是 `OcrTextNotFoundException` 且整屏完全没有期望文字的相近词 → `TARGET_MISSING`。
  - 异常是 `AssertionFailedException` → `ASSERTION_MISMATCH`。
  - 截图文字极少/疑似桌面 → `APP_CRASH`。
  - 都不命中或证据冲突 → `UNKNOWN`。

**可插拔意图:** 后续接真实多模态模型时,只新增 `LlmDiagnosisProvider`(走 RestTemplate + `@Value` 配的模型服务地址,复用 OcrProxyService 的外呼模式),业务链路不动。

### 3.2 持久化

`ReplayStepLog` 实体新增可空列:

- `diag_category` VARCHAR
- `diag_bucket` VARCHAR
- `diag_confidence` DOUBLE
- `diag_explanation` TEXT
- `diag_suggestion` TEXT
- `diag_label` VARCHAR(人工标注的真实根因,评估用,默认 NULL)

配套 `schema.sql` 的 ALTER 迁移(沿用 `ddl-auto=validate`,不开 Hibernate 自动建表)。

### 3.3 sync-api(编排 + 评估)

- `DiagnosisService`:
  - 从失败步骤 + 异常 + failureImg + `ocr.scanAll(img)` + 前序步骤组装 `FailureContext`。
  - 调用 `DiagnosisProvider`,把结果写回 `ReplayStepLog`,并随 SSE 推前端。
  - **严格 try/catch + 超时**:诊断任何异常/超时都静默跳过,绝不影响回放主流程。
  - 从 `ReplayService` 的失败 catch 块调用(失败截图已生成之后)。
- 评估端点:
  - `PUT /api/diagnosis/{stepLogId}/label` —— 人工标注真实根因。
  - `GET /api/diagnosis/eval` —— 在有标注的样本上算准确率 + 混淆矩阵(按 category 与 bucket 两个维度)。

### 3.4 sync-frontend

- 报告里失败步骤新增**诊断卡片**:bucket 徽章(ENV 黄 / REAL 红 / UNKNOWN 灰)+ category + 置信度 + 解释 + 建议 + 人工纠正下拉(写 label)。
- 评估面板:展示准确率与混淆矩阵,读 `GET /api/diagnosis/eval`。

## 4. 数据流

```
步骤失败
  → ReplayService catch 块(已生成 failureImg)
  → DiagnosisService.diagnose(组装 FailureContext)
  → DiagnosisProvider.diagnose → DiagnosisResult
  → 写回 ReplayStepLog(diag_* 列) + SSE 推 step 事件(带 diag 字段)
  → 前端诊断卡片展示
  → (可选)用户人工纠正 → PUT label
  → GET /eval 聚合准确率 + 混淆矩阵
```

## 5. 错误处理与测试

**错误处理:** 诊断是旁路增强,任何失败(provider 异常、OCR 失败、超时)都静默跳过,`diag_*` 留空,回放结果不受影响。

**测试(TDD):**
- `RuleDiagnosisProvider`:每条规则一组用例(网络词命中、弹窗命中、TARGET_MISSING、ASSERTION_MISMATCH、APP_CRASH、证据不足归 UNKNOWN、低置信归 UNKNOWN)。
- `DiagnosisService`:FailureContext 组装正确;provider 抛异常时静默吞掉、回放不中断;结果正确写回。
- 评估计算:给定标注样本,准确率与混淆矩阵数值正确。

## 6. 范围边界

- ✅ 失败时自动诊断、分类、给建议、SSE 推送、持久化。
- ✅ 人工标注 + 准确率/混淆矩阵评估闭环。
- ✅ 可插拔 Provider(v1 规则,后续可换真实多模态模型)。
- ❌ 自动改用例、自动重跑、判定"是否被测应用 bug"。
- ❌ iOS(暂不考虑)。
