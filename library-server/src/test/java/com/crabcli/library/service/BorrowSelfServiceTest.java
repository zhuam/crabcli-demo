package com.crabcli.library.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * BE-2 / Issue #149 验收：读者自助借阅的放行与归属钉定。
 * <ul>
 *   <li>READER token POST /api/borrows 即使请求体传他人 readerId，响应与落库
 *       reader_id 都收权为本人（归属覆盖在 {@code BorrowService#borrow}）；</li>
 *   <li>借出成功 status=BORROWED、dueAt 按读者类型借期（NORMAL 28 天 / TEACHER 56 天）；</li>
 *   <li>六类规则拒绝码对 READER 原样透传 409：READER_INACTIVE / BOOK_WITHDRAWN /
 *       READER_HAS_OVERDUE / RESERVED_FOR_OTHER_READER / QUOTA_EXCEEDED /
 *       NO_AVAILABLE_COPY；</li>
 *   <li>请求体缺字段 / 非法 id 仍在控制器边界 400 VALIDATION_ERROR（带 fields[]）；</li>
 *   <li>LIBRARIAN / ADMIN 为任意读者借出的既有行为不变。</li>
 * </ul>
 * 与其他 IT 共用同一测试库：读者 / 账号 / 书号带 BSS 前缀自建自清，不触碰种子数据。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BorrowSelfServiceTest {

    @Autowired
    MockMvc mockMvc;
    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    JdbcTemplate jdbc;

    private final String unique = String.valueOf(System.nanoTime());

    /** 读者账号（readerId + 登录用户名），密码哈希复用种子 reader01。 */
    private record ReaderAccount(int readerId, String username) {
    }

    @Test
    void readerBorrowIgnoresBodyReaderIdAndPinsSelf() throws Exception {
        ReaderAccount self = createReaderWithAccount("NORMAL");
        int otherReaderId = createReader("NORMAL");
        int bookId = createBook(1);
        try {
            MvcResult result = borrowAs(self.username(), otherReaderId, bookId)
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.readerId").value(self.readerId()))
                    .andExpect(jsonPath("$.bookId").value(bookId))
                    .andExpect(jsonPath("$.status").value("BORROWED"))
                    .andReturn();

            int borrowId = objectMapper.readTree(result.getResponse().getContentAsString())
                    .get("id").asInt();
            // 落库归属同样被服务层覆盖为本人，而非请求体里的他人
            assertThat(jdbc.queryForObject(
                    "SELECT reader_id FROM borrow_records WHERE id = ?", Integer.class, borrowId))
                    .isEqualTo(self.readerId());
        } finally {
            cleanup(bookId);
        }
    }

    @Test
    void readerBorrowDueAtFollowsReaderTypeLoanWeeks() throws Exception {
        ReaderAccount self = createReaderWithAccount("TEACHER");
        int bookId = createBook(1);
        try {
            MvcResult result = borrowAs(self.username(), self.readerId(), bookId)
                    .andExpect(status().isCreated())
                    .andReturn();
            // TEACHER loanWeeks=8 → 56 天
            assertThat(objectMapper.readTree(result.getResponse().getContentAsString())
                    .get("dueAt").asText().substring(0, 10))
                    .isEqualTo(LocalDate.now().plusDays(56).toString());
        } finally {
            cleanup(bookId);
        }
    }

    @Test
    void librarianAndAdminStillBorrowForArbitraryReader() throws Exception {
        int readerId = createReader("NORMAL");
        int librarianBookId = createBook(1);
        int adminBookId = createBook(1);
        try {
            borrowWithToken("librarian", readerId, librarianBookId)
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.readerId").value(readerId));
            borrowWithToken("admin", readerId, adminBookId)
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.readerId").value(readerId));
        } finally {
            cleanup(librarianBookId, adminBookId);
        }
    }

    @Test
    void inactiveReaderIs409ReaderInactive() throws Exception {
        ReaderAccount self = createReaderWithAccount("NORMAL");
        int bookId = createBook(1);
        try {
            jdbc.update("UPDATE readers SET status = 'INACTIVE' WHERE id = ?", self.readerId());
            expectConflict(self.username(), bookId, "READER_INACTIVE");
        } finally {
            cleanup(bookId);
        }
    }

    @Test
    void withdrawnBookIs409BookWithdrawn() throws Exception {
        ReaderAccount self = createReaderWithAccount("NORMAL");
        int bookId = createBook(1);
        try {
            jdbc.update("UPDATE books SET status = 'WITHDRAWN' WHERE id = ?", bookId);
            expectConflict(self.username(), bookId, "BOOK_WITHDRAWN");
        } finally {
            cleanup(bookId);
        }
    }

    @Test
    void readerWithOverdueIs409ReaderHasOverdue() throws Exception {
        ReaderAccount self = createReaderWithAccount("NORMAL");
        int overdueBookId = createBook(1);
        int bookId = createBook(1);
        try {
            insertBorrow(self.readerId(), overdueBookId, LocalDate.now().minusDays(1));
            expectConflict(self.username(), bookId, "READER_HAS_OVERDUE");
        } finally {
            cleanup(overdueBookId, bookId);
        }
    }

    @Test
    void bookHeldByOtherIs409ReservedForOtherReader() throws Exception {
        ReaderAccount self = createReaderWithAccount("NORMAL");
        int otherReaderId = createReader("NORMAL");
        int bookId = createBook(2);
        try {
            insertReservation(otherReaderId, bookId, "HELD");
            expectConflict(self.username(), bookId, "RESERVED_FOR_OTHER_READER");
        } finally {
            cleanup(bookId);
        }
    }

    @Test
    void readerAtQuotaIs409QuotaExceeded() throws Exception {
        ReaderAccount self = createReaderWithAccount("NORMAL");
        int fillBookId = createBook(1);
        int bookId = createBook(1);
        try {
            for (int i = 0; i < 3; i++) {
                insertBorrow(self.readerId(), fillBookId, LocalDate.now().plusDays(7));
            }
            expectConflict(self.username(), bookId, "QUOTA_EXCEEDED");
        } finally {
            cleanup(fillBookId, bookId);
        }
    }

    @Test
    void noAvailableCopyIs409NoAvailableCopy() throws Exception {
        ReaderAccount self = createReaderWithAccount("NORMAL");
        int occupierId = createReader("NORMAL");
        int bookId = createBook(1);
        try {
            insertBorrow(occupierId, bookId, LocalDate.now().plusDays(7));
            expectConflict(self.username(), bookId, "NO_AVAILABLE_COPY");
        } finally {
            cleanup(bookId);
        }
    }

    @Test
    void missingOrIllegalFieldsStill400ValidationWithFields() throws Exception {
        ReaderAccount self = createReaderWithAccount("NORMAL");
        // 缺 readerId：即使 READER 场景会忽略该字段，请求体契约仍要求必填
        mockMvc.perform(post("/api/borrows")
                        .header("Authorization", "Bearer " + tokenFor(self.username()))
                        .contentType("application/json")
                        .content("{\"bookId\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fields[0].field").value("readerId"));

        mockMvc.perform(post("/api/borrows")
                        .header("Authorization", "Bearer " + tokenFor(self.username()))
                        .contentType("application/json")
                        .content("{\"readerId\":%d,\"bookId\":0}".formatted(self.readerId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fields[0].field").value("bookId"));

        cleanup();
    }

    // ---- 请求 helpers ----

    private ResultActions borrowAs(String username, int bodyReaderId, int bookId) throws Exception {
        return borrowWithToken(username, bodyReaderId, bookId);
    }

    private ResultActions borrowWithToken(String username, int bodyReaderId, int bookId)
            throws Exception {
        return mockMvc.perform(post("/api/borrows")
                .header("Authorization", "Bearer " + tokenFor(username))
                .contentType("application/json")
                .content("{\"readerId\":%d,\"bookId\":%d}".formatted(bodyReaderId, bookId)));
    }

    private void expectConflict(String username, int bookId, String code) throws Exception {
        borrowAs(username, 999999, bookId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(code));
    }

    // ---- 造数 helpers（自建自清，BSS 前缀） ----

    private ReaderAccount createReaderWithAccount(String typeCode) {
        String suffix = Long.toHexString(System.nanoTime());
        String cardNo = "BSS-" + unique + "-" + suffix;
        String username = "bss_" + unique + "_" + suffix;
        jdbc.update("INSERT INTO readers (card_no, name, reader_type_code) VALUES (?, ?, ?)",
                cardNo, "自助借阅验收读者", typeCode);
        int readerId = jdbc.queryForObject(
                "SELECT id FROM readers WHERE card_no = ?", Integer.class, cardNo);
        String hash = jdbc.queryForObject(
                "SELECT password_hash FROM app_users WHERE username = 'reader01'", String.class);
        jdbc.update("INSERT INTO app_users (username, password_hash, role, display_name, reader_id) "
                        + "VALUES (?, ?, 'READER', ?, ?)",
                username, hash, "自助借阅验收账号", readerId);
        return new ReaderAccount(readerId, username);
    }

    private int createReader(String typeCode) {
        String cardNo = "BSS-" + unique + "-" + Long.toHexString(System.nanoTime());
        jdbc.update("INSERT INTO readers (card_no, name, reader_type_code) VALUES (?, ?, ?)",
                cardNo, "自助借阅验收读者", typeCode);
        return jdbc.queryForObject("SELECT id FROM readers WHERE card_no = ?", Integer.class, cardNo);
    }

    private int createBook(int totalCopies) {
        String code = "BSS-" + System.nanoTime();
        int categoryId = jdbc.queryForObject("SELECT MIN(id) FROM categories", Integer.class);
        jdbc.update("INSERT INTO books (book_code, title, author, category_id, total_copies) "
                        + "VALUES (?, ?, ?, ?, ?)",
                code, "自助借阅验证书", "测试作者", categoryId, totalCopies);
        return jdbc.queryForObject("SELECT id FROM books WHERE book_code = ?", Integer.class, code);
    }

    private void insertBorrow(int readerId, int bookId, LocalDate dueDate) {
        jdbc.update("INSERT INTO borrow_records (reader_id, book_id, borrowed_at, due_at, status) "
                        + "VALUES (?, ?, ?, ?, 'BORROWED')",
                readerId, bookId, LocalDate.now().minusDays(1) + "T00:00:00.000Z",
                dueDate + "T00:00:00.000Z");
    }

    private void insertReservation(int readerId, int bookId, String status) {
        jdbc.update("INSERT INTO reservations (reader_id, book_id, status, hold_expires_at) "
                        + "VALUES (?, ?, ?, ?)",
                readerId, bookId, status,
                "HELD".equals(status) ? LocalDate.now().plusDays(3) + "T00:00:00.000Z" : null);
    }

    /** 清理本用例牵出的账号 / 读者 / 书 / 借阅 / 预约行（均按 BSS 前缀或自建 id）。 */
    private void cleanup(int... bookIds) {
        for (int bookId : bookIds) {
            jdbc.update("DELETE FROM borrow_records WHERE book_id = ?", bookId);
            jdbc.update("DELETE FROM reservations WHERE book_id = ?", bookId);
            jdbc.update("DELETE FROM books WHERE id = ?", bookId);
        }
        jdbc.update("DELETE FROM app_users WHERE username LIKE ?", "bss_" + unique + "%");
        jdbc.update("DELETE FROM readers WHERE card_no LIKE ?", "BSS-" + unique + "%");
    }

    private String tokenFor(String username) throws Exception {
        String password = switch (username) {
            case "admin" -> "admin123";
            case "librarian" -> "lib123456";
            default -> "reader123";
        };
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType("application/json")
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}"
                                .formatted(username, password)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("token").asText();
    }
}
