package com.crabcli.library.service;

import com.crabcli.library.error.ApiException;
import org.springframework.http.HttpStatus;

/**
 * 分页参数边界校验单一入口（Issue #142）。
 * <p>契约（#115）：{@code page >= 1} 且 {@code 1 <= size <= MAX_PAGE_SIZE}；越界回
 * 400 {@code VALIDATION_ERROR}，message 指明参数名。{@code GET /api/books} 与
 * {@code GET /api/borrows} 共用本入口，避免在两处服务里各写一份判断。
 * <p>无状态纯函数：不依赖 Spring 容器，调用方仍在各自原有位置调用以保持校验顺序
 * （例如 {@code BorrowQueryService} 的 READER 隔离必须先于分页校验）。
 */
public final class PaginationValidator {

    /** 契约上限（#115）：分页 size 最大 100。 */
    public static final int MAX_PAGE_SIZE = 100;

    private PaginationValidator() {
    }

    /**
     * 校验分页参数，非法即抛 {@link ApiException}。
     *
     * @param page 页码，必须 ≥ 1
     * @param size 每页条数，必须在 1 到 {@link #MAX_PAGE_SIZE} 之间
     */
    public static void validate(int page, int size) {
        if (page < 1) {
            throw new ApiException("VALIDATION_ERROR", "page 需不小于 1", HttpStatus.BAD_REQUEST);
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new ApiException("VALIDATION_ERROR", "size 需在 1-" + MAX_PAGE_SIZE + " 之间",
                    HttpStatus.BAD_REQUEST);
        }
    }
}
