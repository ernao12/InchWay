package com.inchway.common.api;

import java.util.List;
import java.util.Objects;

/**
 * 分页结果 {@code {records, total}}（规划 §4.6）。
 *
 * @param records 当前页记录
 * @param total   总记录数
 * @param <T>     记录类型
 */
public record PageResult<T>(List<T> records, long total) {

    public PageResult {
        records = List.copyOf(Objects.requireNonNull(records, "records"));
        if (total < 0) {
            throw new IllegalArgumentException("total 不能为负");
        }
    }
}
