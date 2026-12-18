package tn.rnu.eniso.doserunner.order.support;

import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tn.rnu.eniso.doserunner.testsupport.TestJwt;

import java.time.Duration;

public final class AuthTokens {

    private AuthTokens() {
    }

    public static RequestPostProcessor nurse() {
        return nurse("u-nurse-test");
    }

    public static RequestPostProcessor nurse(String userId) {
        return as(userId, "NURSE");
    }

    public static RequestPostProcessor pharmacist() {
        return pharmacist("u-pharma-test");
    }

    public static RequestPostProcessor pharmacist(String userId) {
        return as(userId, "PHARMACIST");
    }

    public static RequestPostProcessor as(String userId, String... roles) {
        String token = TestJwt.token(userId, userId, Duration.ofMinutes(15), roles);
        return request -> {
            request.addHeader("Authorization", "Bearer " + token);
            return request;
        };
    }
}
