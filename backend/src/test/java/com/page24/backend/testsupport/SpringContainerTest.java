package com.page24.backend.testsupport;

import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * For a test class that uses both Testcontainers and a Spring context. Put it next to the Spring annotation, in place
 * of {@code @Testcontainers}.
 *
 * Spring keeps a test context cached after its class has finished, while the containers of that class are stopped. A
 * context left like that stays alive until the JVM exits, and its connection pool keeps trying to reach a database
 * that is gone, logging warnings with stack traces in the middle of later tests. So the context is closed after the
 * class. Testcontainers stops static containers only after all after-all callbacks, so the context is closed while
 * they are still running, whichever annotation is written first.
 *
 * Without Docker the class is skipped. {@link SpringContainerTestGuardTest} fails if a class has both and does not
 * close its context.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public @interface SpringContainerTest {
}
