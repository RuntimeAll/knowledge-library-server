package com.ruoyi.web.core.security;

import com.ruoyi.common.constant.CacheConstants;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.core.redis.RedisCache;
import com.ruoyi.framework.web.service.TokenService;
import java.time.Duration;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.io.ClassPathResource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

class TokenLifetimeTest {
    private static final Duration WEEK = Duration.ofDays(7);
    private static final int WEEK_MINUTES = Math.toIntExact(WEEK.toMinutes());

    private final RedisCache redis = mock(RedisCache.class);
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    private final LoginUser user = new LoginUser(new SysUser(), Set.of());
    private TokenService tokens;

    @BeforeEach
    void loadPackagedSettings() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        Properties settings = yaml.getObject();
        assertNotNull(settings);
        assertEquals(String.valueOf(WEEK_MINUTES), settings.getProperty("token.expireTime"));
        settings.setProperty("token.secret", "test-only-".repeat(12));
        context.getEnvironment().getPropertySources().addFirst(new PropertiesPropertySource("application", settings));
        context.getBeanFactory().registerSingleton("redisCache", redis);
        context.register(TokenService.class);
        context.refresh();
        tokens = spy(context.getBean(TokenService.class));
        user.getUser().setUserName("admin-test");
        user.setToken("current-session");
    }

    @AfterEach
    void closeContext() {
        context.close();
    }

    @Test
    void loginStoresOneWeekInBothUserAndRedis() {
        doNothing().when(tokens).setUserAgent(user);
        tokens.createToken(user);
        assertWeekWritten();
    }

    @Test
    void activeSessionKeepsItsDeadlineUntilTheRenewalWindow() {
        long deadline = System.currentTimeMillis() + Duration.ofMinutes(21).toMillis();
        user.setExpireTime(deadline);
        tokens.verifyToken(user);
        assertEquals(deadline, user.getExpireTime());
        verifyNoInteractions(redis);
    }

    @Test
    void aStillValidOldSessionRenewsForOneWeekNearExpiry() {
        user.setExpireTime(System.currentTimeMillis() + Duration.ofMinutes(19).toMillis());
        tokens.verifyToken(user);
        assertWeekWritten();
    }

    @Test
    void logoutDeletesOnlyTheCurrentSession() {
        tokens.delLoginUser(user.getToken());
        verify(redis).deleteObject(CacheConstants.LOGIN_TOKEN_KEY + user.getToken());
        verifyNoMoreInteractions(redis);
    }

    private void assertWeekWritten() {
        assertEquals(WEEK.toMillis(), user.getExpireTime() - user.getLoginTime());
        verify(redis).setCacheObject(CacheConstants.LOGIN_TOKEN_KEY + user.getToken(), user, WEEK_MINUTES, TimeUnit.MINUTES);
    }
}
