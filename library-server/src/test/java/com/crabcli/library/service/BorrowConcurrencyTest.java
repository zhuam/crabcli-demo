package com.crabcli.library.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.crabcli.library.auth.LoginUser;
import com.crabcli.library.auth.Role;
import com.crabcli.library.error.ApiException;
import com.crabcli.library.web.dto.BorrowDtos.BorrowRequest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * IMP-1 / PR #176 返工并发回归：单副本图书上，N 个并发 READER 自助借出只能成功一个。
 * 事务 + 条件写（{@code INSERT ... SELECT ... WHERE availableCopies>0 AND active<max}）
 * 之前，check-then-insert 的交错窗口会让 N 个请求都读到可借副本=1 并全部插入。
 */
@SpringBootTest
@ActiveProfiles("test")
class BorrowConcurrencyTest {

    private static final int CONCURRENCY = 8;
    private static final int READER_MAX_BORROW = 3;

    @Autowired
    BorrowService borrowService;
    @Autowired
    JdbcTemplate jdbc;

    private final String tag = "BCT" + System.nanoTime();

    @Test
    void concurrentSelfBorrowOnSingleCopyOnlyOneSucceeds() throws Exception {
        int readerId = createReader();
        int bookId = createBookWithOneCopy();
        LoginUser reader = new LoginUser(1, tag, Role.READER, "并发借阅验证读者", readerId);

        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENCY);
        CountDownLatch ready = new CountDownLatch(CONCURRENCY);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        try {
            for (int i = 0; i < CONCURRENCY; i++) {
                results.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        borrowService.borrow(new BorrowRequest(null, bookId), reader);
                        return "OK";
                    } catch (ApiException e) {
                        return e.code();
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int ok = 0;
            Set<String> rejectCodes = new java.util.HashSet<>();
            for (Future<String> f : results) {
                String r = f.get(30, TimeUnit.SECONDS);
                if ("OK".equals(r)) ok++;
                else rejectCodes.add(r);
            }

            assertThat(ok).as("并发借出只允许一个成功").isEqualTo(1);
            assertThat(rejectCodes).isSubsetOf("NO_AVAILABLE_COPY", "QUOTA_EXCEEDED");

            Long activeRows = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM borrow_records WHERE book_id = ? AND status IN ('BORROWED','LOST')",
                    Long.class, bookId);
            assertThat(activeRows).as("一册书只能落一条占用记录").isEqualTo(1L);

            Long readerActive = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM borrow_records WHERE reader_id = ? AND status IN ('BORROWED','LOST')",
                    Long.class, readerId);
            assertThat(readerActive).as("在借数不得超过读者类型配额").isLessThanOrEqualTo((long) READER_MAX_BORROW);
        } finally {
            pool.shutdownNow();
            cleanup(bookId, readerId);
        }
    }

    private int createReader() {
        String cardNo = tag + "-CARD";
        jdbc.update("INSERT INTO readers (card_no, name, reader_type_code) VALUES (?, ?, ?)",
                cardNo, "并发借阅验证读者", "NORMAL");
        return jdbc.queryForObject("SELECT id FROM readers WHERE card_no = ?", Integer.class, cardNo);
    }

    private int createBookWithOneCopy() {
        String code = tag + "-BOOK";
        int categoryId = jdbc.queryForObject("SELECT MIN(id) FROM categories", Integer.class);
        jdbc.update("INSERT INTO books (book_code, title, author, category_id, total_copies) "
                        + "VALUES (?, ?, ?, ?, 1)",
                code, "并发借阅验证书", "测试作者", categoryId);
        return jdbc.queryForObject("SELECT id FROM books WHERE book_code = ?", Integer.class, code);
    }

    private void cleanup(int bookId, int readerId) {
        jdbc.update("DELETE FROM borrow_records WHERE book_id = ?", bookId);
        jdbc.update("DELETE FROM books WHERE id = ?", bookId);
        jdbc.update("DELETE FROM readers WHERE id = ?", readerId);
    }
}
