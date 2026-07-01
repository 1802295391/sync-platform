package com.sync.api.service;

import org.springframework.scheduling.support.CronExpression;
import java.time.LocalDateTime;

/** cron 规范化/校验/算下次触发。5 字段标准 cron 自动补秒成 Spring 6 字段。 */
public final class CronSupport {

    private CronSupport() {}

    /** "0 2 * * *"(5 段)→ "0 0 2 * * *"(6 段);6 段原样。多余空白折叠成单空格。 */
    public static String normalize(String cron) {
        String trimmed = cron.trim().replaceAll("\\s+", " ");
        int fields = trimmed.isEmpty() ? 0 : trimmed.split(" ").length;
        return fields == 5 ? "0 " + trimmed : trimmed;
    }

    public static boolean isValid(String cron) {
        if (cron == null || cron.isBlank()) return false;
        try {
            return CronExpression.isValidExpression(normalize(cron));
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 从 from 起算下一次触发时间;无解返回 null。 */
    public static LocalDateTime next(String cron, LocalDateTime from) {
        return CronExpression.parse(normalize(cron)).next(from);
    }
}
