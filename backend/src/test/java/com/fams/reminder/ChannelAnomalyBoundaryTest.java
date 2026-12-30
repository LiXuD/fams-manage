package com.fams.reminder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.MasterDataActorContext;
import com.fams.auth.MiniNotificationSmsPort;
import com.fams.masterdata.NotificationChannelConfigPort;
import com.fams.masterdata.NotificationChannelConfigPort.Templates;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;

class ChannelAnomalyBoundaryTest {
    private static final Clock CLOCK = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    private final JdbcTemplate db = mock(JdbcTemplate.class);

    private ConfigurationAnomalyService service(Templates templates) {
        var channels = mock(NotificationChannelConfigPort.class);
        when(channels.currentTemplates()).thenReturn(templates);
        var beans = new StaticListableBeanFactory();
        beans.addBean("sms", mock(MiniNotificationSmsPort.class));
        beans.addBean("wechat", mock(WechatSubscriptionPort.class));
        return new ConfigurationAnomalyService(db, CLOCK, beans.getBeanProvider(MiniNotificationSmsPort.class),
                beans.getBeanProvider(WechatSubscriptionPort.class), channels);
    }

    @Test
    void presentProvidersDoNotHideInvalidOrBlankTemplates() {
        service(new Templates("bad template", " ")).scan();
        var now = Timestamp.from(CLOCK.instant());
        for (String type : java.util.List.of("SMS_CHANNEL_MISSING", "WECHAT_TEMPLATE_MISSING")) {
            verify(db).update(contains("INSERT INTO fams_configuration_anomaly"), eq(type), eq(type + ":default"),
                    eq(now), eq(now), eq(now));
        }
    }

    @Test
    void absentCountReturnsEmptyPage() {
        var page = service(Templates.unconfigured()).list(2, 20);
        assertThat(page.total()).isZero();
        assertThat(page.items()).isEmpty();
    }

    @Test
    void nonPositiveIdStillRequiresAdminButSkipsLookup() {
        var actors = mock(MasterDataActorContext.class);
        var controller = new ConfigurationAnomalyController(service(Templates.unconfigured()), actors);
        assertThat(controller.detail("0").getStatusCode().value()).isEqualTo(404);
        verify(actors).requireSystemAdministrator();
        verifyNoInteractions(db);
    }
}
