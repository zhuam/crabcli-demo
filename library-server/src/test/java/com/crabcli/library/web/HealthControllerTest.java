package com.crabcli.library.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Issue #143 验收：GET /api/health 通过现有 DataSource 执行 SELECT 1。
 * <ul>
 *   <li>UP：真实 SQLite + MockMvc，无 Authorization 头 → 200、status/db=UP、无 error；</li>
 *   <li>DOWN：Mock DataSource/Statement 分别模拟连接获取、语句执行、池初始化失败 → 503，且 error 脱敏。</li>
 * </ul>
 * UP 用例与既有测试共用同一测试库与 Spring 上下文（properties 与 BookControllerTest 一致）。
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:sqlite:target/test-library.db")
@AutoConfigureMockMvc
class HealthControllerTest {

    @Autowired
    MockMvc mockMvc;

    @Test
    void healthReportsUpWithoutAuthentication() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.db").value("UP"))
                .andExpect(jsonPath("$.error").doesNotExist());
    }

    @Test
    void connectionFailureReturns503WithSanitizedError() {
        DataSource ds = mock(DataSource.class);
        try {
            when(ds.getConnection()).thenThrow(new SQLException("secret-internal-detail"));
        } catch (SQLException e) {
            throw new AssertionError(e);
        }

        ResponseEntity<Map<String, Object>> response = new HealthController(ds).health();

        assertDown(response, "secret-internal-detail");
    }

    @Test
    void statementFailureReturns503() throws Exception {
        DataSource ds = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(ds.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.execute("SELECT 1")).thenThrow(new SQLException("db io error"));

        ResponseEntity<Map<String, Object>> response = new HealthController(ds).health();

        assertDown(response, "db io error");
    }

    @Test
    void runtimeFailureReturns503() {
        DataSource ds = mock(DataSource.class);
        try {
            when(ds.getConnection()).thenThrow(new RuntimeException("pool init failed"));
        } catch (Exception e) {
            throw new AssertionError(e);
        }

        ResponseEntity<Map<String, Object>> response = new HealthController(ds).health();

        assertDown(response, "pool init failed");
    }

    private void assertDown(ResponseEntity<Map<String, Object>> response, String leakedDetail) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        Map<String, Object> body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.get("status")).isEqualTo("DOWN");
        assertThat(body.get("db")).isEqualTo("DOWN");
        Object error = body.get("error");
        assertThat(error).isInstanceOf(String.class);
        assertThat((String) error).isNotBlank();
        assertThat((String) error)
                .doesNotContain(leakedDetail)
                .doesNotContain("java.sql")
                .doesNotContain("Exception");
    }
}
