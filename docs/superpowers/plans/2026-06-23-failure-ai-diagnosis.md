# 失败根因 AI 诊断 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 回放步骤失败时自动给出根因分类(ENV/REAL/UNKNOWN 三桶)+ 置信度 + 解释 + 建议,持久化并经 SSE 推前端,配套人工标注 + 准确率/混淆矩阵评估闭环。

**Architecture:** sync-core 定义可插拔 `DiagnosisProvider` 接口 + 领域对象,v1 用基于规则的 `RuleDiagnosisProvider`(读整屏 OCR + 异常类型 + 期望文字),后续可新增 `LlmDiagnosisProvider` 不动业务链路。sync-api 的 `DiagnosisService` 在回放失败 catch 块组装上下文并调用 provider,结果写回 `ReplayStepLog` 的 `diag_*` 列;诊断全程 try/catch 静默,绝不影响回放主流程。评估端点 `PUT /api/diagnosis/{stepLogId}/label` + `GET /api/diagnosis/eval`。前端报告新增诊断卡片 + 人工纠正,新增评估面板。

**Tech Stack:** Spring Boot 3 多模块(common→core→gateway→api)、JPA + MySQL(`ddl-auto=validate` + schema.sql 手写 ALTER)、JUnit5 + Mockito + AssertJ、Vue3 + TS + Pinia + Element Plus。

---

## File Structure

新增(sync-core,新包 `com.sync.core.diagnosis`):
- `Bucket.java` —— 枚举 ENV/REAL/UNKNOWN。
- `DiagnosisCategory.java` —— 7 类枚举,每类带 `bucket()`。
- `DiagnosisResult.java` —— 诊断结果值对象 + 阈值归一化。
- `FailureContext.java` —— 失败上下文值对象。
- `DiagnosisProvider.java` —— 诊断接口。
- `RuleDiagnosisProvider.java` —— v1 规则实现(@Component)。

新增(sync-api):
- `DiagnosisService.java` —— 组装上下文 + 调 provider + 吞异常 + 写回。
- `DiagnosisEvalService.java` —— 评估聚合(纯函数)。
- `controller/DiagnosisController.java` —— label / eval 两个端点。
- 测试:`DiagnosisResultTest`、`RuleDiagnosisProviderTest`(在 sync-core test)、`DiagnosisServiceTest`、`DiagnosisEvalServiceTest`(在 sync-api test)。

修改:
- `sync-core/.../entity/ReplayStepLog.java` —— 加 diag_* 列。
- `sync-core/.../repository/ReplayStepLogRepository.java` —— 加 `findByDiagLabelIsNotNull`。
- `sync-api/src/main/resources/schema.sql` —— 追加 ALTER。
- `sync-api/.../service/ReplayStepLogService.java` —— `pushAndSave` 收 `DiagnosisResult` 并落库 + SSE。
- `sync-api/.../service/ReplayService.java` —— catch 块调用诊断并传入。
- `sync-frontend/src/types/index.ts` —— `ReplayStepLog` 加 diag 字段。
- `sync-frontend/src/api/diagnosis.ts` —— 新增 API 封装。
- `sync-frontend/src/views/ReplayView.vue` —— 诊断卡片 + 人工纠正。
- `sync-frontend/src/views/DiagnosisEvalView.vue` + 路由 + 侧栏入口。

---

### Task 1: 核心枚举与诊断结果值对象

**Files:**
- Create: `sync-core/src/main/java/com/sync/core/diagnosis/Bucket.java`
- Create: `sync-core/src/main/java/com/sync/core/diagnosis/DiagnosisCategory.java`
- Create: `sync-core/src/main/java/com/sync/core/diagnosis/DiagnosisResult.java`
- Test: `sync-core/src/test/java/com/sync/core/diagnosis/DiagnosisResultTest.java`

- [ ] **Step 1: 写失败测试**

```java
package com.sync.core.diagnosis;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class DiagnosisResultTest {

    @Test
    void categoryMapsToCorrectBucket() {
        assertThat(DiagnosisCategory.NETWORK_ERROR.bucket()).isEqualTo(Bucket.ENV);
        assertThat(DiagnosisCategory.POPUP_INTERCEPT.bucket()).isEqualTo(Bucket.ENV);
        assertThat(DiagnosisCategory.APP_CRASH.bucket()).isEqualTo(Bucket.ENV);
        assertThat(DiagnosisCategory.WRONG_PAGE.bucket()).isEqualTo(Bucket.ENV);
        assertThat(DiagnosisCategory.TARGET_MISSING.bucket()).isEqualTo(Bucket.REAL);
        assertThat(DiagnosisCategory.ASSERTION_MISMATCH.bucket()).isEqualTo(Bucket.REAL);
        assertThat(DiagnosisCategory.UNKNOWN.bucket()).isEqualTo(Bucket.UNKNOWN);
    }

    @Test
    void belowThresholdResultIsDowngradedToUnknown() {
        DiagnosisResult r = DiagnosisResult.of(
                DiagnosisCategory.TARGET_MISSING, 0.4, "弱证据", "建议人工确认");
        DiagnosisResult n = r.normalized(0.5);
        assertThat(n.getCategory()).isEqualTo(DiagnosisCategory.UNKNOWN);
        assertThat(n.getBucket()).isEqualTo(Bucket.UNKNOWN);
        assertThat(n.getConfidence()).isEqualTo(0.4);
        assertThat(n.getExplanation()).isEqualTo("弱证据");
    }

    @Test
    void aboveThresholdResultIsUnchanged() {
        DiagnosisResult r = DiagnosisResult.of(
                DiagnosisCategory.NETWORK_ERROR, 0.85, "命中网络异常文字", "重跑即可");
        DiagnosisResult n = r.normalized(0.5);
        assertThat(n.getCategory()).isEqualTo(DiagnosisCategory.NETWORK_ERROR);
        assertThat(n.getBucket()).isEqualTo(Bucket.ENV);
    }
}
```

- [ ] **Step 2: 运行验证失败**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-core test -Dtest=DiagnosisResultTest`
Expected: 编译失败(`Bucket` / `DiagnosisCategory` / `DiagnosisResult` 不存在)。

- [ ] **Step 3: 实现 Bucket**

```java
package com.sync.core.diagnosis;

public enum Bucket {
    ENV,      // 环境失败:重跑或修环境即可
    REAL,     // 真实用例失败:需人工改用例或确认应用 bug
    UNKNOWN   // 证据不足,不下结论
}
```

- [ ] **Step 4: 实现 DiagnosisCategory**

```java
package com.sync.core.diagnosis;

public enum DiagnosisCategory {
    APP_CRASH(Bucket.ENV),
    POPUP_INTERCEPT(Bucket.ENV),
    NETWORK_ERROR(Bucket.ENV),
    WRONG_PAGE(Bucket.ENV),
    TARGET_MISSING(Bucket.REAL),
    ASSERTION_MISMATCH(Bucket.REAL),
    UNKNOWN(Bucket.UNKNOWN);

    private final Bucket bucket;

    DiagnosisCategory(Bucket bucket) {
        this.bucket = bucket;
    }

    public Bucket bucket() {
        return bucket;
    }
}
```

- [ ] **Step 5: 实现 DiagnosisResult**

```java
package com.sync.core.diagnosis;

import lombok.Data;

@Data
public class DiagnosisResult {
    private final DiagnosisCategory category;
    private final Bucket            bucket;
    private final double            confidence;
    private final String            explanation;
    private final String            suggestion;

    public static DiagnosisResult of(DiagnosisCategory category, double confidence,
                                     String explanation, String suggestion) {
        return new DiagnosisResult(category, category.bucket(), confidence,
                explanation, suggestion);
    }

    /** 置信度低于阈值时降级为 UNKNOWN,保留原置信度与解释,便于审计。 */
    public DiagnosisResult normalized(double threshold) {
        if (confidence < threshold && category != DiagnosisCategory.UNKNOWN) {
            return new DiagnosisResult(DiagnosisCategory.UNKNOWN, Bucket.UNKNOWN,
                    confidence, explanation, suggestion);
        }
        return this;
    }
}
```

- [ ] **Step 6: 运行验证通过**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-core test -Dtest=DiagnosisResultTest`
Expected: PASS(3 个测试)。

- [ ] **Step 7: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-core/src/main/java/com/sync/core/diagnosis/Bucket.java sync-core/src/main/java/com/sync/core/diagnosis/DiagnosisCategory.java sync-core/src/main/java/com/sync/core/diagnosis/DiagnosisResult.java sync-core/src/test/java/com/sync/core/diagnosis/DiagnosisResultTest.java && git commit -m "feat(diagnosis): 核心枚举 Bucket/DiagnosisCategory + DiagnosisResult 阈值归一化"
```

---

### Task 2: 失败上下文与 Provider 接口

**Files:**
- Create: `sync-core/src/main/java/com/sync/core/diagnosis/FailureContext.java`
- Create: `sync-core/src/main/java/com/sync/core/diagnosis/DiagnosisProvider.java`

（纯结构定义,无独立测试 —— 行为由 Task 3 的 RuleDiagnosisProvider 测试覆盖。）

- [ ] **Step 1: 实现 FailureContext**

```java
package com.sync.core.diagnosis;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 一次步骤失败的全部证据,喂给 DiagnosisProvider。
 * failureImgBase64 当前规则实现不用,保留给后续多模态 provider。
 */
@Data
@Builder
public class FailureContext {
    private final String       actionType;        // TAP_TEXT | ASSERT | ...(ReplayStep.type)
    private final String       targetText;        // 期望点击/断言的文字,可能为 null
    private final String       exceptionType;     // 异常 simpleName,如 OcrTextNotFoundException
    private final String       exceptionMessage;  // 异常 message
    private final List<String> ocrTexts;          // 失败现场整屏 OCR 文字
    private final List<String> priorStepDescs;    // 前序若干步骤描述
    private final String       failureImgBase64;  // 失败现场截图,可能为空
}
```

- [ ] **Step 2: 实现 DiagnosisProvider**

```java
package com.sync.core.diagnosis;

public interface DiagnosisProvider {
    /** 永不抛异常:实现内部兜底,无法判断时返回 UNKNOWN 结果。 */
    DiagnosisResult diagnose(FailureContext ctx);
}
```

- [ ] **Step 3: 编译验证**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-core compile`
Expected: BUILD SUCCESS。

- [ ] **Step 4: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-core/src/main/java/com/sync/core/diagnosis/FailureContext.java sync-core/src/main/java/com/sync/core/diagnosis/DiagnosisProvider.java && git commit -m "feat(diagnosis): FailureContext 值对象 + DiagnosisProvider 接口"
```

---

### Task 3: 规则诊断实现 RuleDiagnosisProvider

**Files:**
- Create: `sync-core/src/main/java/com/sync/core/diagnosis/RuleDiagnosisProvider.java`
- Test: `sync-core/src/test/java/com/sync/core/diagnosis/RuleDiagnosisProviderTest.java`

规则按顺序匹配,首个命中即采纳;最后统一 `normalized(0.5)` 降级。顺序:NETWORK_ERROR → POPUP_INTERCEPT → ASSERTION_MISMATCH → APP_CRASH → TARGET_MISSING → UNKNOWN。

- [ ] **Step 1: 写失败测试**

```java
package com.sync.core.diagnosis;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RuleDiagnosisProviderTest {

    private final RuleDiagnosisProvider provider = new RuleDiagnosisProvider();

    private FailureContext ctx(String actionType, String target, String exType,
                               String exMsg, List<String> ocr) {
        return FailureContext.builder()
                .actionType(actionType).targetText(target)
                .exceptionType(exType).exceptionMessage(exMsg)
                .ocrTexts(ocr).priorStepDescs(List.of()).failureImgBase64("")
                .build();
    }

    @Test
    void networkKeywordYieldsNetworkError() {
        DiagnosisResult r = provider.diagnose(ctx(
                "TAP_TEXT", "立即下单", "OcrTextNotFoundException",
                "文字 \"立即下单\" 未找到,已重试 3 次",
                List.of("网络异常", "请检查网络", "重试")));
        assertThat(r.getCategory()).isEqualTo(DiagnosisCategory.NETWORK_ERROR);
        assertThat(r.getBucket()).isEqualTo(Bucket.ENV);
        assertThat(r.getConfidence()).isGreaterThanOrEqualTo(0.5);
    }

    @Test
    void popupKeywordWithMissingTargetYieldsPopupIntercept() {
        DiagnosisResult r = provider.diagnose(ctx(
                "TAP_TEXT", "立即下单", "OcrTextNotFoundException",
                "文字 \"立即下单\" 未找到,已重试 3 次",
                List.of("应用需要获取权限", "允许", "拒绝")));
        assertThat(r.getCategory()).isEqualTo(DiagnosisCategory.POPUP_INTERCEPT);
        assertThat(r.getBucket()).isEqualTo(Bucket.ENV);
    }

    @Test
    void assertExceptionYieldsAssertionMismatch() {
        DiagnosisResult r = provider.diagnose(ctx(
                "ASSERT", "订单提交成功", "AssertionFailedException",
                "断言失败,未找到: 订单提交成功",
                List.of("我的订单", "订单详情", "待付款")));
        assertThat(r.getCategory()).isEqualTo(DiagnosisCategory.ASSERTION_MISMATCH);
        assertThat(r.getBucket()).isEqualTo(Bucket.REAL);
    }

    @Test
    void blankScreenWithOcrNotFoundYieldsAppCrash() {
        DiagnosisResult r = provider.diagnose(ctx(
                "TAP_TEXT", "立即下单", "OcrTextNotFoundException",
                "文字 \"立即下单\" 未找到,已重试 3 次",
                List.of("设置")));   // 屏幕几乎空白
        assertThat(r.getCategory()).isEqualTo(DiagnosisCategory.APP_CRASH);
        assertThat(r.getBucket()).isEqualTo(Bucket.ENV);
    }

    @Test
    void ocrNotFoundWithRichScreenYieldsTargetMissing() {
        DiagnosisResult r = provider.diagnose(ctx(
                "TAP_TEXT", "立即下单", "OcrTextNotFoundException",
                "文字 \"立即下单\" 未找到,已重试 3 次",
                List.of("商品详情", "加入购物车", "客服", "收藏", "分享", "评价")));
        assertThat(r.getCategory()).isEqualTo(DiagnosisCategory.TARGET_MISSING);
        assertThat(r.getBucket()).isEqualTo(Bucket.REAL);
    }

    @Test
    void noSignalYieldsUnknown() {
        DiagnosisResult r = provider.diagnose(ctx(
                "SWIPE", null, "RuntimeException", "adb 执行失败",
                List.of("首页", "我的", "消息", "购物车")));
        assertThat(r.getCategory()).isEqualTo(DiagnosisCategory.UNKNOWN);
        assertThat(r.getBucket()).isEqualTo(Bucket.UNKNOWN);
    }
}
```

- [ ] **Step 2: 运行验证失败**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-core test -Dtest=RuleDiagnosisProviderTest`
Expected: 编译失败(`RuleDiagnosisProvider` 不存在)。

- [ ] **Step 3: 实现 RuleDiagnosisProvider**

```java
package com.sync.core.diagnosis;

import org.springframework.stereotype.Component;

import java.util.List;

/**
 * v1 规则诊断:读整屏 OCR 文字 + 异常类型 + 期望文字做匹配。
 * 规则按顺序,首个命中即采纳,最后统一阈值降级。
 */
@Component
public class RuleDiagnosisProvider implements DiagnosisProvider {

    private static final double THRESHOLD = 0.5;

    private static final List<String> NETWORK_KW = List.of(
            "无网络", "网络异常", "网络错误", "加载失败", "请检查网络",
            "连接超时", "网络不可用", "无法连接");

    private static final List<String> POPUP_KW = List.of(
            "允许", "同意", "稍后再说", "立即更新", "版本更新", "权限",
            "跳过广告", "知道了", "去开启", "暂不");

    /** 整屏文字条数 ≤ 此值视为疑似空白/桌面。 */
    private static final int BLANK_SCREEN_MAX_ITEMS = 2;

    @Override
    public DiagnosisResult diagnose(FailureContext ctx) {
        List<String> ocr = ctx.getOcrTexts() != null ? ctx.getOcrTexts() : List.of();
        String exType = ctx.getExceptionType() != null ? ctx.getExceptionType() : "";
        String target = ctx.getTargetText();
        boolean targetVisible = target != null && !target.isBlank()
                && ocr.stream().anyMatch(t -> t != null && t.contains(target));

        DiagnosisResult raw;

        if (containsAny(ocr, NETWORK_KW)) {
            raw = DiagnosisResult.of(DiagnosisCategory.NETWORK_ERROR, 0.85,
                    "整屏 OCR 命中网络异常关键词", "环境问题,恢复网络后重跑");
        } else if (!targetVisible && containsAny(ocr, POPUP_KW)) {
            raw = DiagnosisResult.of(DiagnosisCategory.POPUP_INTERCEPT, 0.7,
                    "整屏命中弹窗关键词且目标文字不可见,疑似被弹窗遮挡",
                    "环境问题,关闭弹窗后重跑");
        } else if ("AssertionFailedException".equals(exType)) {
            raw = DiagnosisResult.of(DiagnosisCategory.ASSERTION_MISMATCH, 0.75,
                    "断言期望的文字未出现,但页面有内容", "真实差异,确认用例预期或应用行为");
        } else if ("OcrTextNotFoundException".equals(exType)
                && ocr.size() <= BLANK_SCREEN_MAX_ITEMS) {
            raw = DiagnosisResult.of(DiagnosisCategory.APP_CRASH, 0.6,
                    "整屏几乎无文字,疑似 App 未在前台或已崩溃", "环境问题,重启 App 后重跑");
        } else if ("OcrTextNotFoundException".equals(exType) && !targetVisible) {
            raw = DiagnosisResult.of(DiagnosisCategory.TARGET_MISSING, 0.65,
                    "页面有内容但目标文字确实不存在", "真实差异,检查用例目标是否已变更");
        } else {
            raw = DiagnosisResult.of(DiagnosisCategory.UNKNOWN, 0.3,
                    "证据不足,无法可靠归因", "建议人工查看失败截图");
        }

        return raw.normalized(THRESHOLD);
    }

    private static boolean containsAny(List<String> ocr, List<String> keywords) {
        for (String line : ocr) {
            if (line == null) continue;
            for (String kw : keywords) {
                if (line.contains(kw)) return true;
            }
        }
        return false;
    }
}
```

- [ ] **Step 4: 运行验证通过**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-core test -Dtest=RuleDiagnosisProviderTest`
Expected: PASS(6 个测试)。

- [ ] **Step 5: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-core/src/main/java/com/sync/core/diagnosis/RuleDiagnosisProvider.java sync-core/src/test/java/com/sync/core/diagnosis/RuleDiagnosisProviderTest.java && git commit -m "feat(diagnosis): RuleDiagnosisProvider v1 规则实现(TDD 6 用例)"
```

---

### Task 4: ReplayStepLog 加诊断列 + schema 迁移

**Files:**
- Modify: `sync-core/src/main/java/com/sync/core/entity/ReplayStepLog.java`
- Modify: `sync-api/src/main/resources/schema.sql`

- [ ] **Step 1: 实体追加诊断列**

在 `ReplayStepLog.java` 末尾 `private String failureImg;` 之后、类右括号 `}` 之前插入:

```java

    // ── AI 失败诊断结果(仅失败步骤可能有,均可空) ──
    @Column(name = "diag_category", length = 32)
    private String diagCategory;

    @Column(name = "diag_bucket", length = 16)
    private String diagBucket;

    @Column(name = "diag_confidence")
    private Double diagConfidence;

    @Column(name = "diag_explanation", columnDefinition = "TEXT")
    private String diagExplanation;

    @Column(name = "diag_suggestion", columnDefinition = "TEXT")
    private String diagSuggestion;

    /** 人工标注的真实根因(评估用),默认 null。 */
    @Column(name = "diag_label", length = 32)
    private String diagLabel;
```

- [ ] **Step 2: schema.sql 追加 ALTER**

在 `sync-api/src/main/resources/schema.sql` 文件末尾追加:

```sql

-- 失败根因 AI 诊断结果列(均可空,仅失败步骤填充)
ALTER TABLE replay_step_logs
  ADD COLUMN IF NOT EXISTS diag_category    VARCHAR(32)  NULL COMMENT '根因分类枚举',
  ADD COLUMN IF NOT EXISTS diag_bucket      VARCHAR(16)  NULL COMMENT 'ENV|REAL|UNKNOWN',
  ADD COLUMN IF NOT EXISTS diag_confidence  DOUBLE       NULL COMMENT '置信度 0~1',
  ADD COLUMN IF NOT EXISTS diag_explanation TEXT         NULL COMMENT '判断依据',
  ADD COLUMN IF NOT EXISTS diag_suggestion  TEXT         NULL COMMENT '建议动作',
  ADD COLUMN IF NOT EXISTS diag_label       VARCHAR(32)  NULL COMMENT '人工标注真实根因(评估用)';
```

- [ ] **Step 3: 编译验证**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-core compile`
Expected: BUILD SUCCESS。

- [ ] **Step 4: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-core/src/main/java/com/sync/core/entity/ReplayStepLog.java sync-api/src/main/resources/schema.sql && git commit -m "feat(diagnosis): ReplayStepLog 加 diag_* 列 + schema ALTER"
```

---

### Task 5: Repository 查询已标注样本

**Files:**
- Modify: `sync-core/src/main/java/com/sync/core/repository/ReplayStepLogRepository.java`

- [ ] **Step 1: 加查询方法**

在 `ReplayStepLogRepository` 接口里 `void deleteByRunId(String runId);` 之后插入:

```java

    /** 有人工标注的样本,用于评估准确率。 */
    List<ReplayStepLog> findByDiagLabelIsNotNull();

    /** 单条按 id 已由 JpaRepository.findById 提供。 */
```

- [ ] **Step 2: 编译验证**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-core compile`
Expected: BUILD SUCCESS。

- [ ] **Step 3: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-core/src/main/java/com/sync/core/repository/ReplayStepLogRepository.java && git commit -m "feat(diagnosis): ReplayStepLogRepository.findByDiagLabelIsNotNull"
```

---

### Task 6: DiagnosisService 组装上下文 + 调 provider + 吞异常

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/service/DiagnosisService.java`
- Test: `sync-api/src/test/java/com/sync/api/service/DiagnosisServiceTest.java`

`diagnose(...)` 接收已生成的失败截图 base64、失败步骤、异常,内部调用 `OcrProxyService.scanAll` 取整屏文字,组装 `FailureContext`,调 provider。**任何异常都返回 null,绝不抛出。**

- [ ] **Step 1: 写失败测试**

```java
package com.sync.api.service;

import com.sync.core.diagnosis.Bucket;
import com.sync.core.diagnosis.DiagnosisCategory;
import com.sync.core.diagnosis.DiagnosisProvider;
import com.sync.core.diagnosis.DiagnosisResult;
import com.sync.core.diagnosis.FailureContext;
import com.sync.core.entity.ReplayStep;
import com.sync.core.service.OcrProxyService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DiagnosisServiceTest {

    @Mock OcrProxyService    ocr;
    @Mock DiagnosisProvider  provider;
    @InjectMocks DiagnosisService service;

    private ReplayStep step(String type, String target) {
        ReplayStep s = new ReplayStep();
        s.setType(type);
        s.setTextTarget(target);
        return s;
    }

    @Test
    void assemblesContextAndReturnsProviderResult() {
        when(ocr.scanAll(anyString())).thenReturn(List.of(
                new OcrProxyService.ScanAllItem("网络异常", 0.5, 0.5)));
        when(provider.diagnose(any(FailureContext.class))).thenReturn(
                DiagnosisResult.of(DiagnosisCategory.NETWORK_ERROR, 0.85, "x", "y"));

        DiagnosisResult r = service.diagnose(
                "FAKEBASE64",
                step("TAP_TEXT", "立即下单"),
                new OcrTextNotFoundException("文字 \"立即下单\" 未找到,已重试 3 次"),
                List.of("打开 App", "登录"));

        assertThat(r).isNotNull();
        assertThat(r.getCategory()).isEqualTo(DiagnosisCategory.NETWORK_ERROR);
        assertThat(r.getBucket()).isEqualTo(Bucket.ENV);
    }

    @Test
    void returnsNullWhenProviderThrows() {
        when(ocr.scanAll(anyString())).thenReturn(List.of());
        when(provider.diagnose(any(FailureContext.class)))
                .thenThrow(new RuntimeException("provider boom"));

        DiagnosisResult r = service.diagnose(
                "FAKEBASE64", step("TAP_TEXT", "x"),
                new RuntimeException("step fail"), List.of());

        assertThat(r).isNull();
    }

    @Test
    void returnsNullWhenFailureImageBlank() {
        DiagnosisResult r = service.diagnose(
                "", step("TAP_TEXT", "x"),
                new RuntimeException("step fail"), List.of());
        assertThat(r).isNull();
    }
}
```

- [ ] **Step 2: 运行验证失败**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api test -Dtest=DiagnosisServiceTest`
Expected: 编译失败(`DiagnosisService` 不存在)。

- [ ] **Step 3: 实现 DiagnosisService**

```java
package com.sync.api.service;

import com.sync.core.diagnosis.DiagnosisProvider;
import com.sync.core.diagnosis.DiagnosisResult;
import com.sync.core.diagnosis.FailureContext;
import com.sync.core.entity.ReplayStep;
import com.sync.core.service.OcrProxyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 旁路失败诊断:在回放失败 catch 块调用,组装上下文并调 provider。
 * 设计为永不抛异常 —— 任何失败返回 null,回放主流程不受影响。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DiagnosisService {

    private final OcrProxyService   ocr;
    private final DiagnosisProvider provider;

    /**
     * @param failureImgBase64 已生成的失败现场截图(base64,可能为空)
     * @param step             失败的步骤
     * @param ex               导致失败的异常
     * @param priorStepDescs   前序步骤描述(用于上下文)
     * @return 诊断结果;无法诊断或出错时返回 null
     */
    public DiagnosisResult diagnose(String failureImgBase64, ReplayStep step,
                                    Throwable ex, List<String> priorStepDescs) {
        if (failureImgBase64 == null || failureImgBase64.isBlank()) {
            return null;
        }
        try {
            List<OcrProxyService.ScanAllItem> items = ocr.scanAll(failureImgBase64);
            List<String> ocrTexts = items.stream()
                    .map(OcrProxyService.ScanAllItem::getText)
                    .toList();

            FailureContext ctx = FailureContext.builder()
                    .actionType(step.getType())
                    .targetText(step.getTextTarget())
                    .exceptionType(ex != null ? ex.getClass().getSimpleName() : "")
                    .exceptionMessage(ex != null ? ex.getMessage() : "")
                    .ocrTexts(ocrTexts)
                    .priorStepDescs(priorStepDescs != null ? priorStepDescs : List.of())
                    .failureImgBase64(failureImgBase64)
                    .build();

            DiagnosisResult result = provider.diagnose(ctx);
            log.info("[Diagnosis] step type={} target='{}' → category={} confidence={}",
                    step.getType(), step.getTextTarget(),
                    result != null ? result.getCategory() : null,
                    result != null ? result.getConfidence() : null);
            return result;
        } catch (Exception e) {
            log.warn("[Diagnosis] failed, skip: {}", e.getMessage());
            return null;
        }
    }
}
```

- [ ] **Step 4: 运行验证通过**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api test -Dtest=DiagnosisServiceTest`
Expected: PASS(3 个测试)。

- [ ] **Step 5: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-api/src/main/java/com/sync/api/service/DiagnosisService.java sync-api/src/test/java/com/sync/api/service/DiagnosisServiceTest.java && git commit -m "feat(diagnosis): DiagnosisService 组装上下文+调 provider+吞异常(TDD)"
```

---

### Task 7: pushAndSave 持久化诊断结果 + SSE 推送

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/service/ReplayStepLogService.java`

给 `pushAndSave` 末尾追加 `DiagnosisResult diag` 形参;落库写 diag_* 列;SSE payload 加 diag 字段。

- [ ] **Step 1: 改导入与方法签名**

在 `ReplayStepLogService.java` 顶部 import 区追加:

```java
import com.sync.core.diagnosis.DiagnosisResult;
```

把方法签名(当前 `String beforeImg, String afterImg, List<String> debugLog, String failureImg)`)改为:

```java
    public void pushAndSave(String runId, int stepIdx, int roundIdx,
                            String actionType,
                            String params, String status, int durationMs,
                            LocalDateTime executedAt,
                            String beforeImg, String afterImg,
                            List<String> debugLog, String failureImg,
                            DiagnosisResult diag) {
```

- [ ] **Step 2: 落库时写 diag 列**

在 `logRepo.save(entry);` 之前(即 `if (failureImg != null ...)` 块之后)插入:

```java
        if (diag != null) {
            entry.setDiagCategory(diag.getCategory().name());
            entry.setDiagBucket(diag.getBucket().name());
            entry.setDiagConfidence(diag.getConfidence());
            entry.setDiagExplanation(diag.getExplanation());
            entry.setDiagSuggestion(diag.getSuggestion());
        }
```

- [ ] **Step 3: SSE payload 加 diag 字段**

在构造 `payload` 的 `payload.put("debugLog", ...);` 之后插入:

```java
            if (diag != null) {
                payload.put("diagCategory",    diag.getCategory().name());
                payload.put("diagBucket",      diag.getBucket().name());
                payload.put("diagConfidence",  diag.getConfidence());
                payload.put("diagExplanation", diag.getExplanation());
                payload.put("diagSuggestion",  diag.getSuggestion());
            }
```

- [ ] **Step 4: 编译验证(预期 ReplayService 调用点编译失败)**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api compile`
Expected: 编译失败,提示 `ReplayService.java` 调用 `pushAndSave` 实参数量不匹配(Task 8 修复)。

- [ ] **Step 5: 提交(连同 Task 8 一起验证,这里先提交服务改动)**

```bash
cd /Users/mt/sync-platform && git add sync-api/src/main/java/com/sync/api/service/ReplayStepLogService.java && git commit -m "feat(diagnosis): pushAndSave 落库 diag_* 列 + SSE 推送诊断字段"
```

---

### Task 8: ReplayService 失败时调用诊断并传入

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/service/ReplayService.java`

注入 `DiagnosisService`;在失败 catch 块(行 335-348)生成 `failureImg` 之后调用诊断;把结果传入 `pushAndSave`(行 382-384)。

- [ ] **Step 1: 注入 DiagnosisService**

在依赖声明区(行 50 `private final ObjectMapper objectMapper;` 之后)插入:

```java
    private final DiagnosisService       diagnosisService;
```

- [ ] **Step 2: 声明 diagnosis 变量**

在行 288 `String failureImg = "";` 之后插入:

```java
                com.sync.core.diagnosis.DiagnosisResult diagnosis = null;
```

- [ ] **Step 3: catch 块里生成 failureImg 后调用诊断**

把 catch 块(行 335-348)改为:在 `debugLog.add("📸 已保存失败现场截图");` 之后、内层 `} catch (Exception se) {` 之前,追加诊断调用。改完整段如下:

```java
                } catch (Exception e) {
                    stepStatus = "error";
                    stepException = e;
                    debugLog.add("❌ " + e.getMessage());
                    log.error("[Replay] Step {} failed: {}", step.getStepOrder(), e.getMessage());
                    // 重试已用尽后的最终失败现场截图 —— 永久存储，无视 saveScreenshots
                    try {
                        String rawFail = screenshot.getBase64Png(targetUdid);
                        failureImg = ImageUtils.resizeToWidth(rawFail, 720, 0.75f);
                        debugLog.add("📸 已保存失败现场截图");
                        // 旁路 AI 诊断:用原图(rawFail)整屏 OCR,失败不影响回放
                        diagnosis = diagnosisService.diagnose(
                                rawFail, step, e,
                                debugLog.isEmpty() ? java.util.List.of()
                                                   : java.util.List.copyOf(debugLog));
                        if (diagnosis != null) {
                            debugLog.add("🔍 诊断: " + diagnosis.getBucket()
                                    + "/" + diagnosis.getCategory()
                                    + " (" + diagnosis.getConfidence() + ") "
                                    + diagnosis.getSuggestion());
                        }
                    } catch (Exception se) {
                        log.warn("[Replay] failure-screenshot failed at step {}: {}", globalIdx, se.getMessage());
                    }
                }
```

- [ ] **Step 4: pushAndSave 传入 diagnosis**

把行 382-384 的调用改为(末尾加 `diagnosis`):

```java
                stepLogService.pushAndSave(runId, globalIdx, round,
                        mapActionType(step.getType()),
                        buildParams(step), stepStatus, durationMs, executedAt, beforeImg, afterImg, debugLog, failureImg, diagnosis);
```

- [ ] **Step 5: 编译验证**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api compile`
Expected: BUILD SUCCESS。

- [ ] **Step 6: 跑回归确保未破坏既有回放测试**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api test -Dtest=ReplayServiceAssertTest,ReplayServiceTapRetryTest,ReplayServiceUpdateTest`
Expected: PASS。

- [ ] **Step 7: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-api/src/main/java/com/sync/api/service/ReplayService.java && git commit -m "feat(diagnosis): 回放失败时调用 DiagnosisService 并随步骤日志落库"
```

---

### Task 9: DiagnosisEvalService 评估聚合(纯函数)

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/service/DiagnosisEvalService.java`
- Test: `sync-api/src/test/java/com/sync/api/service/DiagnosisEvalServiceTest.java`

`evaluate(List<ReplayStepLog>)` 在有标注样本上算:总数、category 命中数与准确率、bucket 命中数与准确率、混淆矩阵(predicted×actual 计数)。

- [ ] **Step 1: 写失败测试**

```java
package com.sync.api.service;

import com.sync.core.entity.ReplayStepLog;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class DiagnosisEvalServiceTest {

    private final DiagnosisEvalService service = new DiagnosisEvalService();

    private ReplayStepLog log(String predicted, String predictedBucket, String label) {
        ReplayStepLog l = new ReplayStepLog();
        l.setDiagCategory(predicted);
        l.setDiagBucket(predictedBucket);
        l.setDiagLabel(label);
        return l;
    }

    @Test
    void computesAccuracyAndBucketAccuracy() {
        // 3 条:2 条 category 命中,第 3 条 category 错但 bucket 仍对(都是 REAL)
        List<ReplayStepLog> logs = List.of(
                log("NETWORK_ERROR", "ENV", "NETWORK_ERROR"),
                log("TARGET_MISSING", "REAL", "TARGET_MISSING"),
                log("TARGET_MISSING", "REAL", "ASSERTION_MISMATCH"));

        DiagnosisEvalService.EvalResult r = service.evaluate(logs);

        assertThat(r.getTotal()).isEqualTo(3);
        assertThat(r.getCorrect()).isEqualTo(2);
        assertThat(r.getAccuracy()).isCloseTo(2.0 / 3, within(1e-9));
        assertThat(r.getBucketCorrect()).isEqualTo(3); // ENV/ENV, REAL/REAL, REAL/REAL
        assertThat(r.getBucketAccuracy()).isCloseTo(1.0, within(1e-9));
    }

    @Test
    void emptyInputYieldsZeroAccuracyNotNaN() {
        DiagnosisEvalService.EvalResult r = service.evaluate(List.of());
        assertThat(r.getTotal()).isEqualTo(0);
        assertThat(r.getAccuracy()).isEqualTo(0.0);
        assertThat(r.getBucketAccuracy()).isEqualTo(0.0);
        assertThat(r.getMatrix()).isEmpty();
    }

    @Test
    void confusionMatrixCountsPredictedActualPairs() {
        List<ReplayStepLog> logs = List.of(
                log("TARGET_MISSING", "REAL", "ASSERTION_MISMATCH"),
                log("TARGET_MISSING", "REAL", "ASSERTION_MISMATCH"),
                log("NETWORK_ERROR", "ENV", "NETWORK_ERROR"));

        DiagnosisEvalService.EvalResult r = service.evaluate(logs);

        assertThat(r.getMatrix()).anySatisfy(cell -> {
            if ("TARGET_MISSING".equals(cell.getPredicted())
                    && "ASSERTION_MISMATCH".equals(cell.getActual())) {
                assertThat(cell.getCount()).isEqualTo(2);
            }
        });
        assertThat(r.getMatrix()).anySatisfy(cell -> {
            if ("NETWORK_ERROR".equals(cell.getPredicted())
                    && "NETWORK_ERROR".equals(cell.getActual())) {
                assertThat(cell.getCount()).isEqualTo(1);
            }
        });
    }
}
```

- [ ] **Step 2: 运行验证失败**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api test -Dtest=DiagnosisEvalServiceTest`
Expected: 编译失败(`DiagnosisEvalService` 不存在)。

- [ ] **Step 3: 实现 DiagnosisEvalService**

```java
package com.sync.api.service;

import com.sync.core.entity.ReplayStepLog;
import lombok.Data;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class DiagnosisEvalService {

    public EvalResult evaluate(List<ReplayStepLog> labeled) {
        int total = labeled.size();
        int correct = 0;
        int bucketCorrect = 0;
        // key: predicted + "|" + actual
        Map<String, Integer> matrixCounts = new LinkedHashMap<>();

        for (ReplayStepLog l : labeled) {
            String predicted = l.getDiagCategory();
            String actual    = l.getDiagLabel();
            if (predicted != null && predicted.equals(actual)) {
                correct++;
            }
            if (bucketOf(predicted).equals(bucketOf(actual))) {
                bucketCorrect++;
            }
            String key = predicted + "|" + actual;
            matrixCounts.merge(key, 1, Integer::sum);
        }

        List<ConfusionCell> matrix = new ArrayList<>();
        for (Map.Entry<String, Integer> e : matrixCounts.entrySet()) {
            String[] parts = e.getKey().split("\\|", 2);
            matrix.add(new ConfusionCell(parts[0], parts.length > 1 ? parts[1] : "", e.getValue()));
        }

        double accuracy       = total == 0 ? 0.0 : (double) correct / total;
        double bucketAccuracy = total == 0 ? 0.0 : (double) bucketCorrect / total;
        return new EvalResult(total, correct, accuracy, bucketCorrect, bucketAccuracy, matrix);
    }

    /** 由 category 名推 bucket;预测列已有 diag_bucket,但 actual(标注)只有 category,统一用映射。 */
    private static String bucketOf(String category) {
        if (category == null) return "UNKNOWN";
        return switch (category) {
            case "APP_CRASH", "POPUP_INTERCEPT", "NETWORK_ERROR", "WRONG_PAGE" -> "ENV";
            case "TARGET_MISSING", "ASSERTION_MISMATCH" -> "REAL";
            default -> "UNKNOWN";
        };
    }

    @Data
    public static class EvalResult {
        private final int total;
        private final int correct;
        private final double accuracy;
        private final int bucketCorrect;
        private final double bucketAccuracy;
        private final List<ConfusionCell> matrix;
    }

    @Data
    public static class ConfusionCell {
        private final String predicted;
        private final String actual;
        private final int count;
    }
}
```

- [ ] **Step 4: 运行验证通过**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api test -Dtest=DiagnosisEvalServiceTest`
Expected: PASS(3 个测试)。

- [ ] **Step 5: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-api/src/main/java/com/sync/api/service/DiagnosisEvalService.java sync-api/src/test/java/com/sync/api/service/DiagnosisEvalServiceTest.java && git commit -m "feat(diagnosis): DiagnosisEvalService 准确率+bucket准确率+混淆矩阵(TDD)"
```

---

### Task 10: DiagnosisController(标注 + 评估端点)

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/controller/DiagnosisController.java`

`PUT /api/diagnosis/{stepLogId}/label` 写 diag_label;`GET /api/diagnosis/eval` 返回 EvalResult。

- [ ] **Step 1: 实现 DiagnosisController**

```java
package com.sync.api.controller;

import com.sync.api.service.DiagnosisEvalService;
import com.sync.core.entity.ReplayStepLog;
import com.sync.core.repository.ReplayStepLogRepository;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/diagnosis")
@RequiredArgsConstructor
public class DiagnosisController {

    private final ReplayStepLogRepository stepLogRepo;
    private final DiagnosisEvalService    evalService;

    /** 人工标注某条失败步骤的真实根因。 */
    @PutMapping("/{stepLogId}/label")
    public ResponseEntity<Void> label(@PathVariable Long stepLogId,
                                      @RequestBody LabelRequest req) {
        return stepLogRepo.findById(stepLogId)
                .map(log -> {
                    log.setDiagLabel(req.getLabel());
                    stepLogRepo.save(log);
                    return ResponseEntity.<Void>noContent().build();
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** 在已标注样本上计算准确率 + 混淆矩阵。 */
    @GetMapping("/eval")
    public DiagnosisEvalService.EvalResult eval() {
        java.util.List<ReplayStepLog> labeled = stepLogRepo.findByDiagLabelIsNotNull();
        return evalService.evaluate(labeled);
    }

    @Data
    public static class LabelRequest {
        private String label;
    }
}
```

- [ ] **Step 2: 编译 + 全量 api 测试**

Run: `cd /Users/mt/sync-platform && mvn -q -pl sync-api test`
Expected: BUILD SUCCESS,全部测试 PASS。

- [ ] **Step 3: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-api/src/main/java/com/sync/api/controller/DiagnosisController.java && git commit -m "feat(diagnosis): DiagnosisController PUT label + GET eval"
```

---

### Task 11: 前端类型 + diagnosis API 封装

**Files:**
- Modify: `sync-frontend/src/types/index.ts:187-199`
- Create: `sync-frontend/src/api/diagnosis.ts`

- [ ] **Step 1: 扩展 ReplayStepLog 类型**

把 `sync-frontend/src/types/index.ts` 的 `ReplayStepLog` 接口(行 187-199)改为(在 `failureImg?` 之后追加 diag 字段):

```typescript
export interface ReplayStepLog {
  id:          number
  runId:       string
  stepIdx:     number
  roundIdx:    number
  actionType:  string
  params:      string | null
  status:      'ok' | 'error'
  durationMs:  number
  executedAt:  string
  debugLog:    string | null
  failureImg?: string | null   // base64 JPEG，重试用尽后最终失败现场截图
  diagCategory?:    string | null
  diagBucket?:      'ENV' | 'REAL' | 'UNKNOWN' | null
  diagConfidence?:  number | null
  diagExplanation?: string | null
  diagSuggestion?:  string | null
  diagLabel?:       string | null
}

export interface ConfusionCell {
  predicted: string
  actual:    string
  count:     number
}

export interface DiagnosisEvalResult {
  total:          number
  correct:        number
  accuracy:       number
  bucketCorrect:  number
  bucketAccuracy: number
  matrix:         ConfusionCell[]
}
```

- [ ] **Step 2: 新增 diagnosis.ts API**

```typescript
import http from './http'
import type { DiagnosisEvalResult } from '../types'

export const labelDiagnosis = (stepLogId: number, label: string): Promise<void> =>
  http.put(`/diagnosis/${stepLogId}/label`, { label })

export const getDiagnosisEval = (): Promise<DiagnosisEvalResult> =>
  http.get('/diagnosis/eval')

/** 可标注的根因枚举(与后端 DiagnosisCategory 一致)。 */
export const DIAGNOSIS_CATEGORIES = [
  'APP_CRASH', 'POPUP_INTERCEPT', 'NETWORK_ERROR', 'WRONG_PAGE',
  'TARGET_MISSING', 'ASSERTION_MISMATCH', 'UNKNOWN',
] as const
```

- [ ] **Step 3: 类型检查**

Run: `cd /Users/mt/sync-platform/sync-frontend && npm run build`
Expected: 构建成功(无 TS 报错)。

- [ ] **Step 4: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-frontend/src/types/index.ts sync-frontend/src/api/diagnosis.ts && git commit -m "feat(diagnosis): 前端 ReplayStepLog diag 字段 + diagnosis API"
```

---

### Task 12: ReplayView 报告诊断卡片 + 人工纠正

**Files:**
- Modify: `sync-frontend/src/views/ReplayView.vue`(step-log 模板 343-369、`<script setup>` import、新增方法与样式)

- [ ] **Step 1: 模板加诊断卡片**

在 `ReplayView.vue` 的失败截图块(行 357-366 `<div v-if="log.failureImg" ...> ... </div>`)之后、`step-log-row` 的右 `</div>`(行 367)之前插入:

```html
                <div v-if="log.diagCategory" class="sl-diag">
                  <span :class="['sl-diag-badge', `sl-diag-badge--${(log.diagBucket || 'UNKNOWN').toLowerCase()}`]">
                    {{ log.diagBucket }}
                  </span>
                  <span class="sl-diag-cat">{{ log.diagCategory }}</span>
                  <span class="sl-diag-conf">置信度 {{ ((log.diagConfidence || 0) * 100).toFixed(0) }}%</span>
                  <div v-if="log.diagExplanation" class="sl-diag-exp">依据:{{ log.diagExplanation }}</div>
                  <div v-if="log.diagSuggestion" class="sl-diag-sug">建议:{{ log.diagSuggestion }}</div>
                  <div class="sl-diag-label">
                    <span class="sl-diag-label-txt">人工纠正:</span>
                    <el-select
                      :model-value="log.diagLabel || undefined"
                      size="small"
                      placeholder="标注真实根因"
                      style="width: 180px"
                      @change="(val: string) => onLabel(log, val)"
                    >
                      <el-option v-for="c in DIAGNOSIS_CATEGORIES" :key="c" :label="c" :value="c" />
                    </el-select>
                  </div>
                </div>
```

- [ ] **Step 2: script 引入 API 与枚举**

在 `ReplayView.vue` 的 `<script setup>` 里,replay API 的 import 语句之后追加:

```typescript
import { labelDiagnosis, DIAGNOSIS_CATEGORIES } from '../api/diagnosis'
import { ElMessage } from 'element-plus'
```

（若该文件已 import `ElMessage`,跳过重复导入。）

- [ ] **Step 3: 新增 onLabel 方法**

在 `<script setup>` 内 `reportData` 定义之后追加:

```typescript
async function onLabel(log: ReplayStepLog, label: string) {
  try {
    await labelDiagnosis(log.id, label)
    log.diagLabel = label
    ElMessage.success('已标注')
  } catch (e) {
    ElMessage.error('标注失败')
  }
}
```

- [ ] **Step 4: 加样式**

在 `ReplayView.vue` 的 `<style scoped>` 末尾追加:

```css
.sl-diag {
  grid-column: 1 / -1;
  margin-top: 8px;
  padding: 8px 10px;
  border-radius: 6px;
  background: #f7f8fa;
  font-size: 12px;
  line-height: 1.6;
}
.sl-diag-badge {
  display: inline-block;
  padding: 1px 8px;
  border-radius: 10px;
  color: #fff;
  font-weight: 600;
  margin-right: 8px;
}
.sl-diag-badge--env { background: #e6a23c; }
.sl-diag-badge--real { background: #f56c6c; }
.sl-diag-badge--unknown { background: #909399; }
.sl-diag-cat { font-weight: 600; margin-right: 8px; }
.sl-diag-conf { color: #909399; }
.sl-diag-exp, .sl-diag-sug { color: #606266; margin-top: 2px; }
.sl-diag-label { margin-top: 6px; display: flex; align-items: center; gap: 6px; }
.sl-diag-label-txt { color: #909399; }
```

- [ ] **Step 5: 构建验证**

Run: `cd /Users/mt/sync-platform/sync-frontend && npm run build`
Expected: 构建成功。

- [ ] **Step 6: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-frontend/src/views/ReplayView.vue && git commit -m "feat(diagnosis): 报告里展示诊断卡片 + 人工纠正下拉"
```

---

### Task 13: 评估面板 DiagnosisEvalView + 路由 + 侧栏入口

**Files:**
- Create: `sync-frontend/src/views/DiagnosisEvalView.vue`
- Modify: `sync-frontend/src/router/index.ts`
- Modify: 侧栏导航组件(下面 Step 3 先定位)

- [ ] **Step 1: 创建 DiagnosisEvalView.vue**

```vue
<template>
  <div class="eval-view">
    <div class="eval-header">
      <h2>诊断评估</h2>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>

    <el-row :gutter="16" class="eval-cards">
      <el-col :span="6">
        <el-card shadow="never"><div class="metric"><div class="metric-num">{{ data?.total ?? 0 }}</div><div class="metric-label">已标注样本</div></div></el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never"><div class="metric"><div class="metric-num">{{ pct(data?.accuracy) }}</div><div class="metric-label">分类准确率</div></div></el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never"><div class="metric"><div class="metric-num">{{ pct(data?.bucketAccuracy) }}</div><div class="metric-label">分桶准确率</div></div></el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never"><div class="metric"><div class="metric-num">{{ data?.correct ?? 0 }}/{{ data?.total ?? 0 }}</div><div class="metric-label">分类命中</div></div></el-card>
      </el-col>
    </el-row>

    <el-card shadow="never" class="matrix-card">
      <template #header>混淆矩阵(预测 × 真实)</template>
      <el-table :data="data?.matrix ?? []" size="small" border>
        <el-table-column prop="predicted" label="预测" />
        <el-table-column prop="actual" label="真实" />
        <el-table-column prop="count" label="数量" width="100" />
      </el-table>
      <el-empty v-if="!data || data.matrix.length === 0" description="暂无标注数据" />
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { getDiagnosisEval } from '../api/diagnosis'
import type { DiagnosisEvalResult } from '../types'
import { ElMessage } from 'element-plus'

const data = ref<DiagnosisEvalResult | null>(null)
const loading = ref(false)

function pct(v?: number | null): string {
  return v == null ? '—' : `${(v * 100).toFixed(1)}%`
}

async function load() {
  loading.value = true
  try {
    data.value = await getDiagnosisEval()
  } catch (e) {
    ElMessage.error('加载评估数据失败')
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.eval-view { padding: 16px; }
.eval-header { display: flex; justify-content: space-between; align-items: center; margin-bottom: 16px; }
.eval-cards { margin-bottom: 16px; }
.metric { text-align: center; padding: 8px 0; }
.metric-num { font-size: 28px; font-weight: 700; color: #303133; }
.metric-label { color: #909399; font-size: 13px; margin-top: 4px; }
.matrix-card { margin-top: 8px; }
</style>
```

- [ ] **Step 2: 注册路由**

先看现有路由写法:

Run: `cd /Users/mt/sync-platform && grep -n "ScheduledTasksView\|path:\|component:" sync-frontend/src/router/index.ts | head -30`

按现有同级路由的写法,在路由数组里 `ScheduledTasksView` 那条之后追加一条(下例为典型 children 写法,以实际文件结构为准对齐缩进):

```typescript
      { path: 'diagnosis-eval', name: 'diagnosis-eval', component: () => import('../views/DiagnosisEvalView.vue') },
```

- [ ] **Step 3: 加侧栏入口**

先定位侧栏菜单文件与"定时任务"入口:

Run: `cd /Users/mt/sync-platform && grep -rn "定时任务\|scheduled-tasks\|ScheduledTasks" sync-frontend/src --include=*.vue | grep -i "menu\|el-menu-item\|router" | head`

在"定时任务"菜单项之后,仿照其写法追加(把 `index` 对齐到 Step 2 注册的路由 path):

```html
        <el-menu-item index="/diagnosis-eval">
          <el-icon><DataAnalysis /></el-icon>
          <span>诊断评估</span>
        </el-menu-item>
```

若该菜单文件用了图标按需导入,在其 `<script setup>` 的图标 import 里追加 `DataAnalysis`(来自 `@element-plus/icons-vue`)。

- [ ] **Step 4: 构建验证**

Run: `cd /Users/mt/sync-platform/sync-frontend && npm run build`
Expected: 构建成功。

- [ ] **Step 5: 提交**

```bash
cd /Users/mt/sync-platform && git add sync-frontend/src/views/DiagnosisEvalView.vue sync-frontend/src/router/index.ts sync-frontend/src && git commit -m "feat(diagnosis): 评估面板视图 + 路由 + 侧栏入口"
```

---

### Task 14: 集成验证 + 数据库迁移 + 冒烟(重启前先问用户)

**Files:** 无新增,仅验证。

- [ ] **Step 1: 后端全量测试**

Run: `cd /Users/mt/sync-platform && mvn -q test`
Expected: 全部模块测试 PASS。

- [ ] **Step 2: 前端构建**

Run: `cd /Users/mt/sync-platform/sync-frontend && npm run build`
Expected: 构建成功。

- [ ] **Step 3: 对运行库执行迁移(ddl-auto=validate 不会自动建列)**

先确认连接信息:

Run: `cd /Users/mt/sync-platform && grep -n "datasource" -A4 sync-api/src/main/resources/application*.yml`

按查到的库名/账号执行 Task 4 的 6 个 `ADD COLUMN`(示例,占位符以实际配置替换):

```bash
mysql -u <user> -p<pass> <db> <<'SQL'
ALTER TABLE replay_step_logs
  ADD COLUMN IF NOT EXISTS diag_category    VARCHAR(32)  NULL,
  ADD COLUMN IF NOT EXISTS diag_bucket      VARCHAR(16)  NULL,
  ADD COLUMN IF NOT EXISTS diag_confidence  DOUBLE       NULL,
  ADD COLUMN IF NOT EXISTS diag_explanation TEXT         NULL,
  ADD COLUMN IF NOT EXISTS diag_suggestion  TEXT         NULL,
  ADD COLUMN IF NOT EXISTS diag_label       VARCHAR(32)  NULL;
SQL
```

- [ ] **Step 4: 询问用户是否重启 sync-api 做冒烟**

不要自行重启。向用户确认后,重启 sync-api,然后:
1. 跑一个会失败的脚本(例如点击一个不存在的文字),在报告里确认出现诊断卡片(bucket 徽章 + category + 置信度 + 建议)。
2. 在诊断卡片用"人工纠正"下拉标注一个根因,确认 `PUT /api/diagnosis/{id}/label` 返回 204。
3. 打开"诊断评估"面板,确认样本数 +1、混淆矩阵出现对应 cell。

- [ ] **Step 5: 收尾**

Announce: "I'm using the finishing-a-development-branch skill to complete this work."
**REQUIRED SUB-SKILL:** Use superpowers:finishing-a-development-branch。

---

## Self-Review

**1. Spec coverage:**
- spec §1 价值/分流 → Task 1 Bucket(ENV/REAL/UNKNOWN)、Task 12/13 前端呈现。✓
- spec §2 7 类 3 桶 + 结果结构 + 阈值降级 → Task 1(枚举 + DiagnosisResult.normalized)。✓
- spec §3.1 Provider 接口 + FailureContext + RuleDiagnosisProvider → Task 2、Task 3。✓
- spec §3.2 ReplayStepLog diag_* 列 + schema ALTER → Task 4;findByDiagLabelIsNotNull → Task 5。✓
- spec §3.3 DiagnosisService(组装+吞异常)+ ReplayService catch 调用 + 评估端点 → Task 6、Task 8、Task 9、Task 10。✓
- spec §3.4 数据流(失败→诊断→落库+SSE→前端→标注→eval)→ Task 7(落库+SSE)、Task 8、Task 12、Task 10。✓
- spec §4 数据流 → 贯穿 Task 6-12。✓
- spec §5 错误处理(静默跳过)→ Task 6 try/catch 返回 null + Task 8 内层 try/catch;测试 → 各 Task 的 TDD。✓
- spec §6 不做自动改用例/重跑 → 计划中无此类任务。✓

**2. Placeholder scan:** 无 TBD/TODO;唯一"以实际为准"的是 Task 13 路由/侧栏(因前端路由结构未逐行读取),已给出定位命令 + 待对齐的具体代码片段,非占位。✓

**3. Type consistency:**
- `DiagnosisResult.of(category, confidence, explanation, suggestion)` 与 `getCategory/getBucket/getConfidence/getExplanation/getSuggestion`(Lombok @Data)在 Task 1/3/6/7 一致。✓
- `FailureContext.builder().actionType/targetText/exceptionType/exceptionMessage/ocrTexts/priorStepDescs/failureImgBase64` 在 Task 2/3/6 一致。✓
- `DiagnosisService.diagnose(String, ReplayStep, Throwable, List<String>)` 在 Task 6 定义、Task 8 调用一致。✓
- `pushAndSave(... , DiagnosisResult diag)` 在 Task 7 定义、Task 8 调用一致(末尾参数)。✓
- `OcrProxyService.ScanAllItem::getText` —— 已确认 ScanAllItem 是 @Data(text/x/y),getText 存在。✓
- `EvalResult{total,correct,accuracy,bucketCorrect,bucketAccuracy,matrix}` + `ConfusionCell{predicted,actual,count}` 在 Task 9 定义、Task 10/11/13 引用一致。✓
- 前端 `diagCategory/diagBucket/diagConfidence/diagExplanation/diagSuggestion/diagLabel` 在 Task 11 类型、Task 12 模板一致。✓
