package com.sync.core.diagnosis;

public enum Bucket {
    ENV,      // 环境失败:重跑或修环境即可
    REAL,     // 真实用例失败:需人工改用例或确认应用 bug
    UNKNOWN   // 证据不足,不下结论
}
