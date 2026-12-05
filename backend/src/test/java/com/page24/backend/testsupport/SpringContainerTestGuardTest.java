package com.page24.backend.testsupport;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.platform.commons.support.AnnotationSupport;
import org.junit.platform.commons.support.ReflectionSupport;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Catches a new test class that combines Testcontainers with a Spring context and leaves that context open (see
 * {@link SpringContainerTest}). It only reads annotations, so it needs no Docker. A class that starts and closes its
 * own application, without a test context, is not concerned.
 */
class SpringContainerTestGuardTest {

    @Test
    @DisplayName("every test class with Testcontainers and a Spring context closes the context after the class")
    void springContextsWithContainersAreClosedAfterTheirClass() {
        List<Class<?>> concerned = ReflectionSupport.findAllClassesInPackage(
                "com.page24.backend",
                type -> AnnotationSupport.isAnnotated(type, Testcontainers.class) && usesSpring(type),
                name -> true);

        // a scan that stopped finding the classes would otherwise pass without checking anything
        assertThat(concerned).hasSizeGreaterThanOrEqualTo(20);
        assertThat(concerned.stream().filter(type -> !closesContextAfterClass(type)).map(Class::getName))
                .as("classes to annotate with @SpringContainerTest instead of @Testcontainers")
                .isEmpty();
    }

    /** {@code @SpringBootTest}, {@code @DataJpaTest} and the like all register the Spring extension. */
    private static boolean usesSpring(Class<?> type) {
        return AnnotationSupport.findRepeatableAnnotations(type, ExtendWith.class).stream()
                .anyMatch(extendWith -> Arrays.asList(extendWith.value()).contains(SpringExtension.class));
    }

    private static boolean closesContextAfterClass(Class<?> type) {
        DirtiesContext dirties = AnnotatedElementUtils.findMergedAnnotation(type, DirtiesContext.class);
        return dirties != null && dirties.classMode() == DirtiesContext.ClassMode.AFTER_CLASS;
    }
}
