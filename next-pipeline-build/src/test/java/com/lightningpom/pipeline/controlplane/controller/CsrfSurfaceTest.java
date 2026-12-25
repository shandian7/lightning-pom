/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.pipeline.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Every write route refuses a request without a CSRF token, and the exemption list is small and named.
 *
 * <p>One route had this assertion already ({@code FileApiTest} checks the upload). That is the shape this whole
 * surface needs: a single guarded route proves nothing about the next one, and the protection is a default —
 * which means the way to lose it is not to write a wrong handler but to add a name to
 * {@code csrf.ignoringRequestMatchers(...)}, where nothing would have noticed.
 *
 * <p>The routes come from the same scan {@code RestSurfaceInventoryTest} uses, so a new controller cannot join
 * the surface quietly and stay unchecked here. The exemption list is hand-written on purpose: it is a claim
 * about what the chain lets through, and forgetting to update it reddens (the second test below), whereas a
 * list that <em>drives</em> what gets checked would go quiet exactly when it matters.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=csrf_admin",
            "lightningpom.security.bootstrap-admin-password=csrf-secret-long-1"
        })
class CsrfSurfaceTest {

    /** Random per run: the file outlives the context, and a fixed name carries the previous run's rows into this one. */
    private static final String DATABASE = "target/csrf-surface-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    /**
     * Writes with no operator session to carry a token, so the credential itself is the authorisation. The
     * webhook door is the third: its caller is a git service that signs the delivery with the hook's secret
     * (HMAC-SHA256 over a timestamp and the body) rather than holding a session. A CSRF token is a session's
     * answer to a cross-site write; asking one of this caller would be asking for a session it never had.
     */
    private static final Set<String> EXEMPT = Set.of(
            "POST /api/v1/agent/enrollment",
            "POST /api/v1/runner/enrollment",
            "POST /api/v1/build-hooks/{configId}",
            // Phase-two pipeline webhook: the caller proves the delivery with the hook's HMAC secret and
            // never holds an operator session, so there is no session CSRF token to present.
            "POST /api/v1/pipeline-hooks/{hookId}",
            // A CI job holding a bearer token minted for one script and one machine. A CSRF token is a
            // session's answer to a cross-site write; this caller never had a session to carry one.
            "POST /api/v1/script-triggers/run",
            // P2#17: a CI job holding a bearer token minted for one build config. Same reason as the script
            // door above - this caller never had a session to carry a CSRF token.
            "POST /api/v1/build-triggers/run");

    /** A floor for this scan: the surface was 16 writes when it was measured, 15 of them guarded. */
    private static final int GUARDED_WRITES_FLOOR = 15;

    @Autowired
    private MockMvc mvc;

    @Test
    void everyGuardedWriteRefusesARequestWithoutAToken() throws Exception {
        List<String> accepted = new ArrayList<>();
        for (String route : guardedWrites()) {
            int status = perform(route);
            if (status != 403) {
                accepted.add(route + " answered " + status);
            }
        }
        assertTrue(
                accepted.isEmpty(),
                "these write routes take a request with no CSRF token, so a page from"
                        + " somewhere else could make them happen: " + accepted
                        + "\nthe only way a route belongs out of this check is EXEMPT, which says why each one is there");
    }

    @Test
    void theExemptWriteIsStillExemptInTheWayTheListClaims() throws Exception {
        List<String> contradicted = new ArrayList<>();
        for (String route : EXEMPT) {
            int status = perform(route);
            if (status == 403) {
                contradicted.add(route + " was refused for a missing token anyway");
            }
        }
        assertTrue(
                contradicted.isEmpty(),
                "this list says these writes carry no session, but the chain sends" + " them to the token check: "
                        + contradicted);
    }

    @Test
    void theScanSeesTheWholeWriteSurface() throws Exception {
        List<String> guarded = guardedWrites();
        System.out.println("[csrf-surface] writes=" + allWrites().size() + " guarded=" + guarded.size() + " exempt="
                + EXEMPT.size() + " firstGuardedSample=" + guarded.getFirst());
        assertTrue(
                guarded.size() >= GUARDED_WRITES_FLOOR,
                "this scan found only " + guarded.size()
                        + " guarded writes, below the floor of " + GUARDED_WRITES_FLOOR + " the surface was measured at"
                        + " - the scan is broken, the chain is not");
    }

    private static List<String> guardedWrites() {
        List<String> guarded = new ArrayList<>(allWrites());
        guarded.removeAll(EXEMPT);
        return guarded;
    }

    private static List<String> allWrites() {
        return routesOf(controllers()).stream()
                .filter(route -> route.startsWith("POST ")
                        || route.startsWith("PUT ")
                        || route.startsWith("PATCH ")
                        || route.startsWith("DELETE "))
                .sorted()
                .toList();
    }

    /**
     * Sent with no session and no token, which is the request an attacker's page can make. The token check runs
     * before the controller, so the body and the path variables never have to be believable.
     */
    private int perform(String route) throws Exception {
        int space = route.indexOf(' ');
        String verb = route.substring(0, space);
        String path = route.substring(space + 1)
                .replaceAll("\\{\\w+}", UUID.randomUUID().toString());
        var request = switch (verb) {
            case "POST" -> post(path).contentType(MediaType.APPLICATION_JSON).content("{}");
            case "PUT" -> put(path).contentType(MediaType.APPLICATION_JSON).content("{}");
            case "PATCH" -> patch(path).contentType(MediaType.APPLICATION_JSON).content("{}");
            case "DELETE" -> delete(path);
            default -> throw new IllegalStateException("a write verb this scan does not know how to send: " + verb);
        };
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    private static List<Class<?>> controllers() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<Class<?>> found = new ArrayList<>();
        for (BeanDefinition candidate :
                scanner.findCandidateComponents("com.lightningpom.pipeline.controlplane.controller")) {
            try {
                found.add(Class.forName(candidate.getBeanClassName()));
            } catch (ClassNotFoundException absent) {
                throw new IllegalStateException(
                        "a scanned controller could not be loaded: " + candidate.getBeanClassName(), absent);
            }
        }
        return found;
    }

    private static List<String> routesOf(List<Class<?>> classes) {
        List<String> routes = new ArrayList<>();
        for (Class<?> controller : classes) {
            RequestMapping base = AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class);
            List<String> bases = base == null || base.value().length == 0 ? List.of("") : Arrays.asList(base.value());
            for (Method method : controller.getDeclaredMethods()) {
                collect(routes, "GET", bases, valueOf(method, GetMapping.class));
                collect(routes, "POST", bases, valueOf(method, PostMapping.class));
                collect(routes, "PUT", bases, valueOf(method, PutMapping.class));
                collect(routes, "PATCH", bases, valueOf(method, PatchMapping.class));
                collect(routes, "DELETE", bases, valueOf(method, DeleteMapping.class));
            }
        }
        return routes;
    }

    private static void collect(List<String> routes, String verb, List<String> bases, List<String> paths) {
        for (String base : bases) {
            for (String path : paths) {
                String joined = (base.endsWith("/") ? base.substring(0, base.length() - 1) : base)
                        + (path.startsWith("/") ? path : "/" + path);
                if (joined.length() > 1 && joined.endsWith("/")) {
                    joined = joined.substring(0, joined.length() - 1);
                }
                routes.add(verb + " " + joined);
            }
        }
    }

    private static List<String> valueOf(Method method, Class<? extends java.lang.annotation.Annotation> mapping) {
        if (mapping == GetMapping.class) {
            GetMapping m = AnnotatedElementUtils.findMergedAnnotation(method, GetMapping.class);
            return m == null ? List.of() : Arrays.asList(m.value());
        }
        if (mapping == PostMapping.class) {
            PostMapping m = AnnotatedElementUtils.findMergedAnnotation(method, PostMapping.class);
            return m == null ? List.of() : Arrays.asList(m.value());
        }
        if (mapping == PutMapping.class) {
            PutMapping m = AnnotatedElementUtils.findMergedAnnotation(method, PutMapping.class);
            return m == null ? List.of() : Arrays.asList(m.value());
        }
        if (mapping == PatchMapping.class) {
            PatchMapping m = AnnotatedElementUtils.findMergedAnnotation(method, PatchMapping.class);
            return m == null ? List.of() : Arrays.asList(m.value());
        }
        DeleteMapping m = AnnotatedElementUtils.findMergedAnnotation(method, DeleteMapping.class);
        return m == null ? List.of() : Arrays.asList(m.value());
    }
}
