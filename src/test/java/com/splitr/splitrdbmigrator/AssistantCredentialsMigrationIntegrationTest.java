package com.splitr.splitrdbmigrator;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("local-postgres")
class AssistantCredentialsMigrationIntegrationTest {

    /** Random 64-char lowercase hex, so runs never collide on the unique hash index. */
    private static String hash() {
        byte[] bytes = new byte[32];
        new java.security.SecureRandom().nextBytes(bytes);
        return java.util.HexFormat.of().formatHex(bytes);
    }

    private JdbcTemplate jdbcTemplate;
    private String suffix;
    private String userId;

    @Autowired
    public void setDataSource(DataSource dataSource) {
        this.jdbcTemplate = new JdbcTemplate(dataSource);
    }

    @BeforeEach
    void createUser() {
        suffix = Long.toString(System.nanoTime());
        userId = "usr_asc_" + suffix;
        jdbcTemplate.update(
                "INSERT INTO users (id, clerk_id, email, name, referral_code) VALUES (?, ?, ?, 'Siri', ?)",
                userId, "clerk_asc_" + suffix, "asc-" + suffix + "@example.com", "S" + suffix);
    }

    private void insert(String id, String installationId, String hash, String revokedAt, String reason) {
        jdbcTemplate.update("""
                INSERT INTO assistant_credentials (id, user_id, clerk_session_id, installation_id, platform, scopes,
                    refresh_token_hash, expires_at, revoked_at, revoked_reason, created_at, updated_at)
                VALUES (?, ?, 'sess_1', ?, 'ios', 'groups:read', ?, NOW() + INTERVAL '90 days',
                    CAST(? AS TIMESTAMPTZ), ?, NOW(), NOW())
                """, id, userId, installationId, hash, revokedAt, reason);
    }

    @Test
    @DisplayName("assistant_credentials has the columns the backend entity maps")
    void tableShape() {
        List<String> columns = jdbcTemplate.queryForList(
                "SELECT column_name FROM information_schema.columns WHERE table_name = 'assistant_credentials'",
                String.class);
        assertThat(columns).contains("id", "user_id", "clerk_session_id", "installation_id", "device_name",
                "platform", "scopes", "refresh_token_hash", "previous_token_hash", "rotated_at", "expires_at",
                "last_used_at", "revoked_at", "revoked_reason", "created_at", "updated_at", "is_deleted", "version");
    }

    @Test
    @DisplayName("only one live credential per user and app install, but revoked ones may repeat it")
    void oneLiveCredentialPerInstall() {
        insert("asc_1_" + suffix, "install-1", hash(), null, null);
        assertThatThrownBy(() -> insert("asc_2_" + suffix, "install-1", hash(), null, null))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uq_assistant_credentials_active_install");

        jdbcTemplate.update("UPDATE assistant_credentials SET revoked_at = NOW(), revoked_reason = 'replaced' "
                + "WHERE id = ?", "asc_1_" + suffix);
        assertThatCode(() -> insert("asc_2_" + suffix, "install-1", hash(), null, null)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("refresh token hash must be 64 lowercase hex characters")
    void hashFormatChecked() {
        assertThatThrownBy(() -> insert("asc_bad_" + suffix, "install-x", "spa_rt_raw_token", null, null))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_assistant_credentials_refresh_hash");
    }

    @Test
    @DisplayName("revoked_at and revoked_reason are set together, with a known reason")
    void revokedFieldsAgree() {
        assertThatThrownBy(() -> insert("asc_r1_" + suffix, "install-r1", hash(), "2026-01-01T00:00:00Z", null))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_assistant_credentials_revoked");
        assertThatThrownBy(() -> insert("asc_r2_" + suffix, "install-r2", hash(), "2026-01-01T00:00:00Z", "because"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_assistant_credentials_revoked_reason");
    }

    @Test
    @DisplayName("platform is limited to ios")
    void platformChecked() {
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO assistant_credentials (id, user_id, clerk_session_id, installation_id, platform, scopes,
                    refresh_token_hash, expires_at, created_at, updated_at)
                VALUES (?, ?, 'sess_1', 'install-p', 'android', 'groups:read', ?, NOW(), NOW(), NOW())
                """, "asc_p_" + suffix, userId, hash()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_assistant_credentials_platform");
    }
}
