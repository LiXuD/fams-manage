package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.NotificationChannelConfigReplaceRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class NotificationVersionGuardTest {
    private final NotificationChannelRepository channels = mock(NotificationChannelRepository.class);
    private final NotificationChannelConfigService service = new NotificationChannelConfigService(channels,
            mock(IdentityMasterDataRepository.class), mock(MasterDataFingerprint.class),
            new ObjectMapper(), Clock.systemUTC());

    @Test
    void publishedConfigurationAndDeliveryUseTheSameVersion() {
        when(channels.state()).thenReturn(new NotificationChannelState(4, 9L));
        when(channels.find(9)).thenReturn(new NotificationChannelRow(9, 4, "ACTIVE", "sms", "wx",
                5, "admin", Instant.EPOCH));
        var current = service.current();
        assertThat(current.getVersion()).isEqualTo(4L);
        assertThat(current.getActorAccountId()).isEqualTo("5");
        assertThat(service.currentTemplates()).isEqualTo(new NotificationChannelConfigPort.Templates(
                current.getSmsTemplate(), current.getWechatTemplate()));
    }

    @Test
    void missingOrUninitializedStateReturnsEmptyConfiguration() {
        when(channels.state()).thenReturn(null, null, new NotificationChannelState(0, null));
        for (int i = 0; i < 2; i++) {
            var current = service.current();
            assertThat(current.getVersion()).isZero();
            assertThat(current.getSmsTemplate()).isEmpty();
            assertThat(current.getWechatTemplate()).isEmpty();
            assertThat(service.currentTemplates()).isEqualTo(NotificationChannelConfigPort.Templates.unconfigured());
        }
    }

    @Test
    void danglingVersionNeverAppearsAsDisabledChannels() {
        when(channels.state()).thenReturn(new NotificationChannelState(1, 3L));
        var failure = assertThrows(MasterDataOperationException.class, service::currentTemplates);
        assertThat(failure.code()).isEqualTo("MASTER_DATA_NOT_FOUND");
    }

    @Test
    void nullAndMalformedTemplatesRejectedBeforeLock() {
        reject(null, "MASTER_DATA_INVALID");
        reject("invalid id", "NOTIFICATION_CHANNEL_TEMPLATE_INVALID");
        reject("a".repeat(81), "NOTIFICATION_CHANNEL_TEMPLATE_INVALID");
        verify(channels, never()).lockState();
    }

    @Test
    void missingStateAndUnknownActorCannotOpenVersion() {
        when(channels.lockState()).thenReturn(null, new NotificationChannelState(1, 3L));
        reject("sms", "NOTIFICATION_CHANNEL_VERSION_CONFLICT");
        reject("sms", "MASTER_DATA_NOT_FOUND");
        verify(channels, never()).insert(any());
    }

    @Test
    void lostSupersessionAndInsertRaceCannotActivateReplacement() {
        when(channels.lockState()).thenReturn(new NotificationChannelState(1, 3L));
        when(channels.accountUsername(5)).thenReturn("admin");
        when(channels.find(3)).thenReturn(new NotificationChannelRow(3, 1, "ACTIVE", "sms", "wx",
                5, "admin", Instant.EPOCH));
        when(channels.supersede(3)).thenReturn(0, 1);
        reject(" ", "NOTIFICATION_CHANNEL_VERSION_CONFLICT");
        verify(channels, never()).insert(any());
        reject("sms", "NOTIFICATION_CHANNEL_VERSION_CONFLICT");
        verify(channels).insert(any());
        verify(channels, never()).activate(org.mockito.Mockito.anyLong(), org.mockito.Mockito.anyLong(),
                org.mockito.Mockito.anyLong());
    }

    private void reject(String sms, String code) {
        var request = new NotificationChannelConfigReplaceRequest(sms, "wx");
        var failure = assertThrows(MasterDataOperationException.class,
                () -> service.replace(5, 1, request, "replace", UUID.randomUUID()));
        assertThat(failure.code()).isEqualTo(code);
    }
}
