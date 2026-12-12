package com.crabcli.library.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * BE-3 / Issue #150 验收：读者自助预约的放行与归属钉定。SecurityConfig 对
 * POST /api/reservations 放行至 authenticated，归属由服务层钉定：
 * <ul>
 *   <li>READER 对 availableCopies=0 的书建预约 → 201 WAITING、queuePosition 从 1 起，
 *       响应 readerId 恒为本人；显式传他人 readerId（含 ?readerId 参数）被静默覆盖，
 *       落库只产生本人预约行；</li>
 *   <li>既有 409 拒绝码对 READER 原样透传：READER_INACTIVE / ALREADY_BORROWED /
 *       DUPLICATE_RESERVATION / RESERVATION_NOT_ALLOWED（校验链顺序不变）；</li>
 *   <li>400 校验错误仍是统一错误体（含 fields[]）；无 token → 401 UNAUTHENTICATED；</li>
 *   <li>LIBRARIAN / ADMIN 按请求体 readerId 为任意读者建预约的既有行为不变。</li>
 * </ul>
 * 与其他 IT 共用同一测试库：读者 / 账号 / 书号带 B3SS 前缀自建自清，不依赖也不改动种子。
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:sqlite:target/test-library.db")
@AutoConfigureMockMvc
class ReservationSelfServiceTest {

    @Autowired
    MockMvc mockMvc;
    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    JdbcTemplate jdbc;

    /** 读者账号（readerId + 登录用户名），密码复用 reader01 的哈希。 */
    private record ReaderAccount(int readerId, String username) {
    }

    @Test
    void readerReservesFullyBorrowedBookWithForeignReaderIdPinToSelf() throws Exception {
        ReaderAccount reader = createReaderWithAccount("ACTIVE");
        ReaderAccount other = createReaderWithAccount("ACTIVE");
        int occupierId = createReader("ACTIVE");
        int bookId = createBook(1);
        try {
            occupyOnlyCopy(occupierId, bookId);

            // 验收 1+2：显式传他人 readerId（请求体）→ 仍落本人、WAITING、queuePosition 1
            reserveAs(reader.username(), other.readerId(), bookId)
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.readerId").value(reader.readerId()))
                    .andExpect(jsonPath("$.status").value("WAITING"))
                    .andExpect(jsonPath("$.queuePosition").value(1));

            // 不产生他人预约行：预约行只剩本人这一条
            int reservedForOther = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM reservations WHERE book_id = ? AND reader_id = ?",
                    Integer.class, bookId, other.readerId());
            assertThat(reservedForOther).isZero();
        } finally {
            cleanup(bookId, reader, other);
        }
    }

    @Test
    void readerQueryParamReaderIdIsIgnoredOnCreate() throws Exception {
        ReaderAccount reader = createReaderWithAccount("ACTIVE");
        ReaderAccount other = createReaderWithAccount("ACTIVE");
        int occupierId = createReader("ACTIVE");
        int bookId = createBook(1);
        try {
            occupyOnlyCopy(occupierId, bookId);

            // 请求体与 query 同时传他人 readerId（请求体形状不变，#150 不改 DTO）
            MvcResult result = mockMvc.perform(post("/api/reservations")
                            .header("Authorization", "Bearer " + tokenFor(reader.username()))
                            .param("readerId", String.valueOf(other.readerId()))
                            .contentType("application/json")
                            .content("{\"readerId\":%d,\"bookId\":%d}"
                                    .formatted(other.readerId(), bookId)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.readerId").value(reader.readerId()))
                    .andReturn();

            int reservationId = objectMapper.readTree(result.getResponse().getContentAsString())
                    .get("id").asInt();
            int persistedReaderId = jdbc.queryForObject(
                    "SELECT reader_id FROM reservations WHERE id = ?", Integer.class, reservationId);
            assertThat(persistedReaderId).isEqualTo(reader.readerId());
        } finally {
            cleanup(bookId, reader, other);
        }
    }

    @Test
    void readerBuildsSecondQueuePositionTwo() throws Exception {
        ReaderAccount first = createReaderWithAccount("ACTIVE");
        ReaderAccount second = createReaderWithAccount("ACTIVE");
        int occupierId = createReader("ACTIVE");
        int bookId = createBook(1);
        try {
            occupyOnlyCopy(occupierId, bookId);
            reserveAs(first.username(), first.readerId(), bookId)
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.queuePosition").value(1));
            reserveAs(second.username(), second.readerId(), bookId)
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.queuePosition").value(2));
        } finally {
            cleanup(bookId, first, second);
        }
    }

    @Test
    void readerInactiveReaderStill409ReaderInactive() throws Exception {
        ReaderAccount reader = createReaderWithAccount("INACTIVE");
        int bookId = createBook(1);
        try {
            reserveAs(reader.username(), reader.readerId(), bookId)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("READER_INACTIVE"))
                    .andExpect(jsonPath("$.message", containsString("已注销")));
        } finally {
            cleanup(bookId, reader);
        }
    }

    @Test
    void readerAlreadyBorrowedStill409AlreadyBorrowed() throws Exception {
        ReaderAccount reader = createReaderWithAccount("ACTIVE");
        int bookId = createBook(2);
        try {
            borrowViaAdmin(reader.readerId(), bookId);
            reserveAs(reader.username(), reader.readerId(), bookId)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("ALREADY_BORROWED"));
        } finally {
            cleanup(bookId, reader);
        }
    }

    @Test
    void readerDuplicateReservationStill409() throws Exception {
        ReaderAccount reader = createReaderWithAccount("ACTIVE");
        int occupierId = createReader("ACTIVE");
        int bookId = createBook(1);
        try {
            occupyOnlyCopy(occupierId, bookId);
            reserveAs(reader.username(), reader.readerId(), bookId).andExpect(status().isCreated());
            reserveAs(reader.username(), reader.readerId(), bookId)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("DUPLICATE_RESERVATION"));
        } finally {
            cleanup(bookId, reader);
        }
    }

    @Test
    void readerOnAvailableCopyStill409ReservationNotAllowed() throws Exception {
        ReaderAccount reader = createReaderWithAccount("ACTIVE");
        int bookId = createBook(2);
        try {
            reserveAs(reader.username(), reader.readerId(), bookId)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("RESERVATION_NOT_ALLOWED"))
                    .andExpect(jsonPath("$.message", containsString("可借")));
        } finally {
            cleanup(bookId, reader);
        }
    }

    @Test
    void readerMissingBookIdIs400WithFields() throws Exception {
        ReaderAccount reader = createReaderWithAccount("ACTIVE");
        try {
            mockMvc.perform(post("/api/reservations")
                            .header("Authorization", "Bearer " + tokenFor(reader.username()))
                            .contentType("application/json")
                            .content("{\"bookId\":1}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.fields[0].field").value("readerId"));
        } finally {
            cleanup(-1, reader);
        }
    }

    @Test
    void anonymousCreateIs401Unauthenticated() throws Exception {
        mockMvc.perform(post("/api/reservations")
                        .contentType("application/json")
                        .content("{\"readerId\":1,\"bookId\":1}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void librarianAndAdminStillCreateForAnyReader() throws Exception {
        ReaderAccount reader = createReaderWithAccount("ACTIVE");
        int occupierId = createReader("ACTIVE");
        int thirdReaderId = createReader("ACTIVE");
        int bookId = createBook(1);
        try {
            occupyOnlyCopy(occupierId, bookId);

            mockMvc.perform(post("/api/reservations")
                            .header("Authorization", "Bearer " + tokenFor("librarian"))
                            .contentType("application/json")
                            .content("{\"readerId\":%d,\"bookId\":%d}".formatted(reader.readerId(), bookId)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.readerId").value(reader.readerId()))
                    .andExpect(jsonPath("$.status").value("WAITING"));

            mockMvc.perform(post("/api/reservations")
                            .header("Authorization", "Bearer " + tokenFor("admin"))
                            .contentType("application/json")
                            .content("{\"readerId\":%d,\"bookId\":%d}".formatted(thirdReaderId, bookId)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.readerId").value(thirdReaderId));
        } finally {
            cleanup(bookId, reader);
            jdbc.update("DELETE FROM readers WHERE id IN (?, ?)", occupierId, thirdReaderId);
        }
    }

    // ---- 请求与造数 helpers（自建自清，B3SS 前缀） ----

    private ResultActions reserveAs(String username, int readerId, int bookId) throws Exception {
        return mockMvc.perform(post("/api/reservations")
                .header("Authorization", "Bearer " + tokenFor(username))
                .contentType("application/json")
                .content("{\"readerId\":%d,\"bookId\":%d}".formatted(readerId, bookId)));
    }

    private void occupyOnlyCopy(int readerId, int bookId) throws Exception {
        borrowViaAdmin(readerId, bookId);
    }

    private void borrowViaAdmin(int readerId, int bookId) throws Exception {
        mockMvc.perform(post("/api/borrows")
                        .header("Authorization", "Bearer " + tokenFor("admin"))
                        .contentType("application/json")
                        .content("{\"readerId\":%d,\"bookId\":%d}".formatted(readerId, bookId)))
                .andExpect(status().isCreated());
    }

    private ReaderAccount createReaderWithAccount(String status) {
        int readerId = createReader(status);
        String username = "b3ss_" + readerId + "_" + System.nanoTime();
        String hash = jdbc.queryForObject(
                "SELECT password_hash FROM app_users WHERE username = 'reader01'", String.class);
        jdbc.update("INSERT INTO app_users (username, password_hash, role, display_name, reader_id) "
                        + "VALUES (?, ?, 'READER', ?, ?)",
                username, hash, "自助预约验收账号", readerId);
        return new ReaderAccount(readerId, username);
    }

    private int createReader(String status) {
        String cardNo = "B3SS-" + System.nanoTime();
        jdbc.update("INSERT INTO readers (card_no, name, reader_type_code, status) VALUES (?, ?, ?, ?)",
                cardNo, "自助预约验收读者", "NORMAL", status);
        return jdbc.queryForObject("SELECT id FROM readers WHERE card_no = ?", Integer.class, cardNo);
    }

    private int createBook(int totalCopies) {
        String code = "B3SS-" + System.nanoTime();
        int categoryId = jdbc.queryForObject("SELECT MIN(id) FROM categories", Integer.class);
        jdbc.update("INSERT INTO books (book_code, title, author, category_id, total_copies) "
                        + "VALUES (?, ?, ?, ?, ?)",
                code, "自助预约验证书", "测试作者", categoryId, totalCopies);
        return jdbc.queryForObject("SELECT id FROM books WHERE book_code = ?", Integer.class, code);
    }

    private String tokenFor(String username) throws Exception {
        String password = switch (username) {
            case "admin" -> "admin123";
            case "librarian" -> "lib123456";
            default -> "reader123";
        };
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType("application/json")
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, password)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("token").asText();
    }

    /** 清理本用例牵出的数据（预约 / 借阅 / 书 / 账号 / 读者，均按自建标识删）。 */
    private void cleanup(int bookId, ReaderAccount... accounts) {
        if (bookId > 0) {
            jdbc.update("DELETE FROM reservations WHERE book_id = ?", bookId);
            jdbc.update("DELETE FROM borrow_records WHERE book_id = ?", bookId);
            jdbc.update("DELETE FROM books WHERE id = ?", bookId);
        }
        for (ReaderAccount account : accounts) {
            jdbc.update("DELETE FROM app_users WHERE username = ?", account.username());
            jdbc.update("DELETE FROM readers WHERE id = ?", account.readerId());
        }
    }
}
