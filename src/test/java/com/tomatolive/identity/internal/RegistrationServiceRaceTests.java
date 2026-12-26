package com.tomatolive.identity.internal;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.rider.RiderAccounts;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

/** The check-then-insert race: the pre-check passes, then the unique index rejects the insert. */
class RegistrationServiceRaceTests {

    @Test
    void duplicateKeyOnInsertBecomes409AndNothingElseIsWritten() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.encode(anyString())).thenReturn("hash");
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);
        when(jdbc.update(anyString(), any(Object[].class))).thenThrow(new DuplicateKeyException("uq"));
        var service = new RegistrationService(jdbc, encoder, mock(TokenIssuer.class), mock(RiderAccounts.class));

        assertThatThrownBy(() ->
                        service.registerCustomer(new RegisterRequest("a@example.com", "Passw0rd!x", "Ann", null, null)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        e -> org.assertj.core.api.Assertions.assertThat(e.code())
                                .isEqualTo(ErrorCode.CONFLICT));
        verify(jdbc, never())
                .update(org.mockito.ArgumentMatchers.startsWith("INSERT INTO customer"), any(Object[].class));
    }
}
