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
package com.lightningpom.platform.controlplane.config;

import java.io.IOException;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

/**
 * The place the operator interface is served from: the control plane's own classpath, same origin.
 *
 * <p>This is the half of the frontend plan that the backend owes. The API contract says a UI is expected to be
 * served here rather than from another host, which is what keeps the session cookie's {@code SameSite=lax} the
 * honest setting it is documented as and why there is no CORS configuration to reason about.
 *
 * <p><b>Everything under {@code /api/} and {@code /actuator/} is left exactly as it was.</b> A shell that answers
 * for an unknown path is what a client-side router needs; a shell that answers for an unknown <em>API</em> path is
 * a 404 turned into a page of HTML, which is the failure a JSON client cannot tell apart from a working server.
 * The exclusion covers {@code /api/v1/agent/session} for the same reason - the machine's own endpoint must never
 * be answered with a page - and the management namespace for the same one: the actuator's handler mapping is
 * registered ahead of the static one, so a real endpoint (health, metrics) wins, while a management path this
 * deployment did not expose has to stay a 404 rather than becoming a page. The precedence questions ("does a
 * controller route get shadowed by a file of the same name?") are not settled by reading this comment;
 * {@code SpaShellTest} and {@code ActuatorEndpointTest} answer each of them against the assembled context.
 */
@Configuration
public class SpaShellConfiguration {

    /**
     * The application shell. {@code next-control-plane/src/main/resources/static/index.html} is the slot a
     * frontend build is dropped into; it now carries the real bundle and the shell mount point. The sentence
     * still inside the div is what the browser paints before the script runs, so a bundle that fails to load
     * leaves a true sentence rather than a blank window.
     */
    private static final String SHELL = "static/index.html";

    /**
     * Which requests may load the interface without a session: a GET whose path is not under {@code /api/}.
     *
     * <p>Written as a matcher rather than a pattern list because a client-side router's paths are not known
     * here - {@code /tenants}, {@code /agents/xyz/commands}, whatever the build adds next - and a shell that
     * only answers {@code /} forces the router into hash-based URLs for no reason. The exclusion of
     * {@code /api/} is the whole safety of that openness: every answer the API can give stays behind the rules
     * that already govern it.
     */
    public static final RequestMatcher SHELL_MATCHER = request -> "GET".equals(request.getMethod())
            && request.getRequestURI() != null
            && !request.getRequestURI().startsWith("/api/");

    /**
     * A hashed build asset may be cached for a year: its name changes when its bytes change, so a browser that
     * never asks again is asking for exactly the file it already has. One year is the ceiling HTTP allows for
     * {@code max-age}, and {@code immutable} tells the browser not to revalidate even on a reload.
     *
     * <p>The one file under {@code /assets/} that the build does not rename is {@code ui/public/assets/shell.css};
     * it is covered by this header too, and that is deliberate: it styles only the sentence painted before any
     * script runs, so a stale copy costs a font stack and a colour, not a broken screen. Changing its bytes means
     * renaming it (or changing its query string) - a new URL is the only unbuster an immutable response has.
     */
    private static final CacheControl HASHED_ASSET_CACHE =
            CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable();

    /**
     * The shell names the hashed assets, so a browser must revalidate it before reusing it; a year-old shell
     * would point at file names the current build no longer ships.
     */
    private static final CacheControl SHELL_CACHE = CacheControl.noCache();

    @Bean
    WebMvcConfigurer spaShellConfigurer() {
        return new WebMvcConfigurer() {
            @Override
            public void addResourceHandlers(ResourceHandlerRegistry registry) {
                // Registering /** here replaces Boot's default static mapping rather than competing with it:
                // the registry is keyed by pattern, and configurers are applied in order. Which mapping actually
                // answers is a question a test settles, not a comment.
                //
                // The /assets/ handler is a narrower pattern, so it wins over /** without changing the
                // fallback: a request under /assets/ is a file the build named, never a client route, and the
                // shell must not answer for one. Registering it separately is also what makes the year-long
                // cache possible: the /** handler serves the shell, which must be revalidated.
                registry.addResourceHandler("/assets/**")
                        .addResourceLocations("classpath:/static/assets/")
                        .setCacheControl(HASHED_ASSET_CACHE);
                registry.addResourceHandler("/**")
                        .addResourceLocations("classpath:/static/")
                        .setCacheControl(SHELL_CACHE)
                        .resourceChain(false)
                        .addResolver(new ShellFallbackResolver());
            }
        };
    }

    /**
     * Serves the real file when the classpath has it, the shell when a client route asks for a path that only
     * the router knows, and nothing at all for {@code /api/} or {@code /actuator/}.
     */
    private static final class ShellFallbackResolver extends PathResourceResolver {

        @Override
        protected Resource getResource(String resourcePath, Resource location) throws IOException {
            Resource requested = location.createRelative(resourcePath);
            if (requested.isReadable()) {
                return requested;
            }
            if (resourcePath.startsWith("api/")
                    || resourcePath.equals("actuator")
                    || resourcePath.startsWith("actuator/")) {
                // No shell for an API or management path: an unknown route under /api/ stays the 404 it has
                // always been, and a management endpoint this deployment did not expose is answered by the
                // error contract instead of by the console's page.
                return null;
            }
            Resource shell = new ClassPathResource(SHELL);
            return shell.isReadable() ? shell : null;
        }
    }
}
