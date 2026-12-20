package vn.anpay.backend.ai.service;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import vn.anpay.backend.common.security.CurrentUser;

import java.time.Duration;
import java.time.YearMonth;
import java.util.Set;

/** A short-lived selection, never the original message, transaction rows or reply. */
@Component
class MonthlyChatMemory {
    enum Topic { INCOME, SPENDING, SERVICES, PROMOTIONS }
    record Selection(YearMonth month, Set<Topic> topics, ChatDecision.View view, YearMonth comparisonMonth) {
        Selection(YearMonth month, Set<Topic> topics, ChatDecision.View view) {
            this(month, topics, view, null);
        }
    }

    private static final Duration TTL = Duration.ofMinutes(10);
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    MonthlyChatMemory(StringRedisTemplate redis, ObjectMapper mapper) {
        this.redis = redis;
        this.mapper = mapper;
    }

    Selection recall(CurrentUser user) {
        try {
            String value = redis.opsForValue().get(key(user));
            return value == null ? null : mapper.readValue(value, Selection.class);
        } catch (DataAccessException | JacksonException ignored) {
            return null;
        }
    }

    void remember(CurrentUser user, Selection selection) {
        try {
            if (selection == null) redis.delete(key(user));
            else redis.opsForValue().set(key(user), mapper.writeValueAsString(selection), TTL);
        } catch (DataAccessException | JacksonException ignored) {
            // A cache outage must not prevent a standalone question from being answered.
        }
    }

    private static String key(CurrentUser user) {
        return "ai:monthly:" + user.userId() + ":" + user.sessionId();
    }
}
