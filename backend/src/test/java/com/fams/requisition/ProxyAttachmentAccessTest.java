package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.auth.Role;
import com.fams.proxy.ProxyReceiptPort;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;

class ProxyAttachmentAccessTest {
    private final ProxyConfirmationRepository repository = mock(ProxyConfirmationRepository.class);
    private final ProxyReceiptPort port = mock(ProxyReceiptPort.class);
    private ProxyConfirmationAttachmentPort access;

    @BeforeEach
    void configured() {
        when(port.businessType()).thenReturn("REPAIR");
        access = new ProxyConfirmationAttachmentPort(mock(JdbcTemplate.class), repository, List.of(port));
    }

    @ParameterizedTest
    @CsvSource({"ASSET_ADMIN,DRAFT,2,true,false", "ASSET_ADMIN,PENDING,2,false,true",
            "EMPLOYEE,PENDING,1,true,false", "WAREHOUSE_OPERATOR,DRAFT,1,false,true",
            "WAREHOUSE_OPERATOR,PENDING,2,true,true", "WAREHOUSE_OPERATOR,PENDING,2,false,false"})
    void draftIsPrivateAndOperatorsRequireCreatorOrProcessorScope(
            Role role, String status, long creator, boolean processor, boolean allowed) {
        configure(status, creator, processor);
        Runnable read = () -> access.requireReaderLocked(1, Set.of(role), 3);
        if (allowed) {
            assertThatCode(read::run).doesNotThrowAnyException();
        } else {
            assertThatThrownBy(read::run).isInstanceOf(RequisitionFailure.class).hasMessage("REQUISITION_UNAVAILABLE");
        }
    }

    @Test
    void uploadRequiresCurrentProcessorAndDraftOwnership() {
        assertThatThrownBy(() -> access.requireReaderLocked(1, Set.of(Role.ASSET_ADMIN), 3))
                .hasMessage("REQUISITION_UNAVAILABLE");
        configure("DRAFT", 1, true);
        assertThatCode(() -> access.requireUploadAccess(1, 3)).doesNotThrowAnyException();
        assertThatThrownBy(() -> access.requireWritable(1, 3, 9, true)).hasMessage("PROXY_RECEIPT_VERSION_CONFLICT");
        configure("DRAFT", 2, true);
        assertThatThrownBy(() -> access.requireWritable(1, 3, 4, true)).hasMessage("PROXY_RECEIPT_EVIDENCE_FROZEN");
        configure("DRAFT", 1, false);
        assertThatThrownBy(() -> access.requireWritable(1, 3, 4, true)).hasMessage("PROXY_RECEIPT_EVIDENCE_FROZEN");
        configure("APPROVED", 1, true);
        assertThatThrownBy(() -> access.requireWritable(1, 3, 4, true)).hasMessage("PROXY_RECEIPT_EVIDENCE_FROZEN");
        assertThatThrownBy(() -> access.registered(1, 3, 4)).hasMessage("PROXY_RECEIPT_VERSION_CONFLICT");
    }

    private void configure(String status, long creator, boolean processor) {
        var row = new ProxyConfirmationRepository.AttachmentState("REPAIR", 5, status, creator, 4);
        when(repository.attachmentHint(3)).thenReturn(row);
        when(repository.attachmentState(3, true)).thenReturn(row);
        when(repository.attachmentState(3, false)).thenReturn(row);
        when(port.currentProcessor(1, 5, true)).thenReturn(processor);
        when(port.currentProcessor(1, 5, false)).thenReturn(processor);
    }
}
