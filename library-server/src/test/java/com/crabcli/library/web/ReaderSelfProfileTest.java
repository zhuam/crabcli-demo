package com.crabcli.library.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * BE-1 / Issue #148 验收：{@code GET /api/readers/me} 读者本人档案。
 * <ul>
 *   <li>验收 1：READER token → 200，cardNo 与账号关联档案一致，maxBorrow /
 *       activeBorrowCount 为实时派生值（maxBorrow 读 reader_types，在借计数读
 *       borrow_records）；</li>
 *   <li>验收 2：携带 {@code ?readerId=<他人>} 仍返回本人档案，参数被忽略；</li>
 *   <li>验收 3：LIBRARIAN / ADMIN token → 403 FORBIDDEN；</li>
 *   <li>验收 4：无 token → 401 UNAUTHENTICATED，非法 token 同 401；</li>
 *   <li>验收 5：既有 {@code GET /api/readers} 对 LIBRARIAN / ADMIN 行为不变；</li>
 *   <li>边界：READER 账号 readerId 为空 → 403 而非 500。</li>
 * </ul>
 * 与其他 IT 共用同一测试库：读者 / 账号 / 书号带 SP148 前缀自建自清（不依赖种子）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReaderSelfProfileTest {

    @Autowired
    MockMvc mockMvc;
    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    JdbcTemplate jdbc;

    /** 自建读者 + 登录账号；密码哈希复用 reader01 的种子哈希（明文 reader123）。 */
    private record ReaderAccount(int readerId, String cardNo, String username) {
    }

    @Test
    void readerGetsOwnProfileWithLiveDerivedReadings() throws Exception {
        // TEACHER 配额 6（data.sql），用于证明 maxBorrow 实时读 reader_types 而非写死
        ReaderAccount account = createReaderWithAccount("TEACHER");
        int bookId = createBook();
        try {
            // BORROWED 与未赔 LOST 计入；RETURNED 与已赔 LOST_PAID 不计 → 共 2
            insertBorrow(account.readerId(), bookId, "BORROWED", null);
            insertBorrow(account.readerId(), bookId, "LOST", "PENDING");
            insertBorrow(account.readerId(), bookId, "RETURNED", null);
            insertBorrow(account.readerId(), bookId, "LOST_PAID", "PAID");

            mockMvc.perform(get("/api/readers/me")
                            .header("Authorization", "Bearer " + tokenFor(account.username())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(account.readerId()))
                    .andExpect(jsonPath("$.cardNo").value(account.cardNo()))
                    .andExpect(jsonPath("$.readerTypeCode").value("TEACHER"))
                    .andExpect(jsonPath("$.maxBorrow").value(6))
                    .andExpect(jsonPath("$.activeBorrowCount").value(2));
        } finally {
            cleanup(account, bookId);
        }
    }

    @Test
    void readerIdQueryParamIsIgnoredAndSelfIsAlwaysReturned() throws Exception {
        ReaderAccount self = createReaderWithAccount("NORMAL");
        ReaderAccount other = createReaderWithAccount("NORMAL");
        try {
            // 携带他人 id：仍返回本人，而非他人档案
            mockMvc.perform(get("/api/readers/me")
                            .param("readerId", String.valueOf(other.readerId()))
                            .header("Authorization", "Bearer " + tokenFor(self.username())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(self.readerId()))
                    .andExpect(jsonPath("$.cardNo").value(self.cardNo()));

            // 携带不存在的 id：同样返回本人
            mockMvc.perform(get("/api/readers/me")
                            .param("readerId", "999999999")
                            .header("Authorization", "Bearer " + tokenFor(self.username())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(self.readerId()))
                    .andExpect(jsonPath("$.cardNo").value(self.cardNo()));
        } finally {
            cleanup(self);
            cleanup(other);
        }
    }

    @Test
    void librarianAndAdminTokensAre403Forbidden() throws Exception {
        for (String username : new String[]{"librarian", "admin"}) {
            mockMvc.perform(get("/api/readers/me")
                            .header("Authorization", "Bearer " + tokenFor(username)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                    .andExpect(jsonPath("$.message").value("没有操作权限"));
        }
    }

    @Test
    void missingOrGarbageTokenIs401Unauthenticated() throws Exception {
        mockMvc.perform(get("/api/readers/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.message").value("未登录或登录凭证无效"));

        mockMvc.perform(get("/api/readers/me")
                        .header("Authorization", "Bearer not.a.jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void existingReadersListBehaviorIsUnchanged() throws Exception {
        // 馆员域列表对 LIBRARIAN / ADMIN 仍放行
        mockMvc.perform(get("/api/readers")
                        .header("Authorization", "Bearer " + tokenFor("librarian")))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/readers")
                        .header("Authorization", "Bearer " + tokenFor("admin")))
                .andExpect(status().isOk());

        // READER 仍被 /api/readers/** blanket 规则拒绝（新规则只精确匹配 /me）
        ReaderAccount account = createReaderWithAccount("NORMAL");
        try {
            mockMvc.perform(get("/api/readers")
                            .header("Authorization", "Bearer " + tokenFor(account.username())))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        } finally {
            cleanup(account);
        }
    }

    @Test
    void readerAccountWithoutProfileLinkIs403Not500() throws Exception {
        String username = createReaderAccountWithoutProfile();
        try {
            mockMvc.perform(get("/api/readers/me")
                            .header("Authorization", "Bearer " + tokenFor(username)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        } finally {
            jdbc.update("DELETE FROM app_users WHERE username = ?", username);
        }
    }

    // ---- 造数 helpers（自建自清，SP148 前缀） ----

    private ReaderAccount createReaderWithAccount(String readerTypeCode) {
        String suffix = Long.toHexString(System.nanoTime());
        String cardNo = "SP148-" + suffix;
        String username = "sp148_" + suffix;
        jdbc.update("INSERT INTO readers (card_no, name, reader_type_code) VALUES (?, ?, ?)",
                cardNo, "本人档案验收读者", readerTypeCode);
        int readerId = jdbc.queryForObject(
                "SELECT id FROM readers WHERE card_no = ?", Integer.class, cardNo);
        String hash = jdbc.queryForObject(
                "SELECT password_hash FROM app_users WHERE username = 'reader01'", String.class);
        jdbc.update("INSERT INTO app_users (username, password_hash, role, display_name, reader_id) "
                        + "VALUES (?, ?, 'READER', ?, ?)",
                username, hash, "本人档案验收账号", readerId);
        return new ReaderAccount(readerId, cardNo, username);
    }

    /** READER 角色但 reader_id 为空（数据异常），用于锁定服务层空值保护返回 403 而非 500。 */
    private String createReaderAccountWithoutProfile() {
        String username = "sp148_np_" + Long.toHexString(System.nanoTime());
        String hash = jdbc.queryForObject(
                "SELECT password_hash FROM app_users WHERE username = 'reader01'", String.class);
        jdbc.update("INSERT INTO app_users (username, password_hash, role, display_name, reader_id) "
                        + "VALUES (?, ?, 'READER', ?, NULL)",
                username, hash, "无档案例外账号");
        return username;
    }

    private int createBook() {
        String code = "SP148-" + System.nanoTime();
        int categoryId = jdbc.queryForObject("SELECT MIN(id) FROM categories", Integer.class);
        jdbc.update("INSERT INTO books (book_code, title, author, category_id, total_copies) "
                        + "VALUES (?, ?, ?, ?, ?)",
                code, "本人档案验证书", "测试作者", categoryId, 1);
        return jdbc.queryForObject("SELECT id FROM books WHERE book_code = ?", Integer.class, code);
    }

    private void insertBorrow(int readerId, int bookId, String status, String compensationStatus) {
        jdbc.update("INSERT INTO borrow_records (reader_id, book_id, borrowed_at, due_at, status, "
                        + "compensation_status) VALUES (?, ?, '2026-09-14T00:00:00.000Z', "
                        + "'2026-10-12T00:00:00.000Z', ?, ?)",
                readerId, bookId, status, compensationStatus);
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

    /** 按外键依赖序清理：borrow_records → books，account → readers。 */
    private void cleanup(ReaderAccount account, int... bookIds) {
        for (int bookId : bookIds) {
            jdbc.update("DELETE FROM borrow_records WHERE book_id = ?", bookId);
            jdbc.update("DELETE FROM books WHERE id = ?", bookId);
        }
        jdbc.update("DELETE FROM borrow_records WHERE reader_id = ?", account.readerId());
        jdbc.update("DELETE FROM app_users WHERE username = ?", account.username());
        jdbc.update("DELETE FROM readers WHERE id = ?", account.readerId());
    }
}
