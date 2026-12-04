package com.fams.local;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fams.auth.MiniSmsPort;
import com.fams.auth.MiniWechatIdentityPort;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class LocalMiniServerApplicationTest {

    @Test
    void productTestsDoNotLoadTheManualLauncherOrItsDoubles() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("fams-product");
            context.register(LocalMiniServerApplication.class, LocalMiniServerApplication.LocalDoubles.class);
            context.refresh();

            assertTrue(context.getBeansOfType(LocalMiniServerApplication.class).isEmpty());
            assertTrue(context.getBeansOfType(MiniWechatIdentityPort.class).isEmpty());
            assertTrue(context.getBeansOfType(MiniSmsPort.class).isEmpty());
        }
    }

    @Test
    void theLocalProfileLoadsBothDoubles() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("fams-product", LocalMiniServerApplication.LOCAL_MINI_PROFILE);
            context.register(LocalMiniServerApplication.LocalDoubles.class);
            context.refresh();

            assertEquals(1, context.getBeansOfType(MiniWechatIdentityPort.class).size());
            assertEquals(1, context.getBeansOfType(MiniSmsPort.class).size());
        }
    }
}
