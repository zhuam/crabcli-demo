package com.crabcli.library.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.crabcli.library.error.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;

/**
 * {@link PaginationValidator} 边界单元测试（Issue #142）。
 * <p>证明单一入口在合法边界放行、越界回 400 VALIDATION_ERROR 且 message 指明参数，
 * page 判断先于 size、size 上限取自 {@link PaginationValidator#MAX_PAGE_SIZE}。
 */
class PaginationValidatorTest {

    @ParameterizedTest
    @CsvSource({"1,1", "1,20", "1,100", "5,20"})
    void validBoundariesPass(int page, int size) {
        assertThatCode(() -> PaginationValidator.validate(page, size)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource({"0,20", "-1,20"})
    void pageBelowOneIs400ValidationError(int page, int size) {
        assertValidationError(page, size, "page 需不小于 1");
    }

    @ParameterizedTest
    @CsvSource({"1,0", "1,-5", "1,101", "1,1000"})
    void sizeOutOfRangeIs400ValidationError(int page, int size) {
        assertValidationError(page, size, "size 需在 1-100 之间");
    }

    @Test
    void pageCheckPrecedesSizeCheckWhenBothInvalid() {
        // 保持原有判断顺序：两者都非法时先报 page
        assertValidationError(0, 101, "page 需不小于 1");
    }

    private static void assertValidationError(int page, int size, String expectedMessage) {
        assertThatThrownBy(() -> PaginationValidator.validate(page, size))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("VALIDATION_ERROR");
                    assertThat(e.httpStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getMessage()).isEqualTo(expectedMessage);
                });
    }
}
