/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.web;

import lombok.Data;

import java.util.Collections;
import java.util.List;

@Data
public class PageResult<T> {
    private List<T> list;
    private Long total;
    private Integer current;
    private Integer size;
    private Integer pages;

    public PageResult() {
    }

    public PageResult(List<T> list, Long total, Integer current, Integer size) {
        this.list = list;
        this.total = total;
        this.current = current;
        this.size = PageQuery.normalizeSize(size);
        this.pages = (int) Math.ceil((double) total / this.size);
    }
    public static <T> PageResult<T> of(List<T> list, Long total, Integer current, Integer size) {
        return new PageResult<>(list, total, current, size);
    }
    public static <T> PageResult<T> of(List<T> list, Long total, PageQuery query) {
        return new PageResult<>(list, total, query.getCurrent(), query.getSize());
    }
    public static <T> PageResult<T> empty() {
        return new PageResult<>(Collections.emptyList(), 0L, 1, 10);
    }
    public static <T> PageResult<T> empty(PageQuery query) {
        return new PageResult<>(Collections.emptyList(), 0L, query.getCurrent(), query.getSize());
    }
}
