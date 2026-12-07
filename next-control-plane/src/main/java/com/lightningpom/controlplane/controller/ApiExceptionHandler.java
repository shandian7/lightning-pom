package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.docker.DockerExecNotFoundException;
import com.lightningpom.controlplane.docker.DockerPullNotFoundException;
import com.lightningpom.controlplane.error.ErrorView;
import com.lightningpom.controlplane.transfer.UploadTooLargeException;
import com.lightningpom.core.agent.AgentAlreadyEnrolledException;
import com.lightningpom.core.agent.AgentNameAlreadyTakenException;
import com.lightningpom.core.ai.AiCatalogConflictException;
import com.lightningpom.core.ai.AiCatalogException;
import com.lightningpom.core.alert.AlertChannelNotFoundException;
import com.lightningpom.core.alert.AlertChannelTakenException;
import com.lightningpom.core.alert.AlertDeliveryNotFoundException;
import com.lightningpom.core.alert.AlertRuleNotFoundException;
import com.lightningpom.core.alert.AlertRuleTakenException;
import com.lightningpom.core.build.BuildConfigNameTakenException;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildReleaseNotFoundException;
import com.lightningpom.core.build.BuildRepositoryInUseException;
import com.lightningpom.core.build.BuildRunNotFoundException;
import com.lightningpom.core.build.GitRepositoryNotFoundException;
import com.lightningpom.core.build.GitRepositoryTakenException;
import com.lightningpom.core.command.CommandBatchNotFoundException;
import com.lightningpom.core.command.CommandRunNotFoundException;
import com.lightningpom.core.docker.DockerRegistryNotFoundException;
import com.lightningpom.core.docker.DockerRegistryTakenException;
import com.lightningpom.core.identity.LoginNameAlreadyTakenException;
import com.lightningpom.core.security.PlatformAdminUserNotFoundException;
import com.lightningpom.core.security.RoleNotFoundException;
import com.lightningpom.core.security.RowScopeDeniedException;
import com.lightningpom.core.service.ServiceNameTakenException;
import com.lightningpom.core.service.ServiceNotFoundException;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * The only place HTTP status codes are decided, so a use case's refusal and a transport error cannot
 * drift into two different meanings for the same situation.
 *
 * <p>A rejected login carries no detail: the answer is the same whether the name, the password or the
 * tenant membership was the problem. An authorization refusal does carry the action name, because the
 * caller is already known and the message is for the operator reading their own permissions.
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    /** The one sentence a bug's caller reads; the reason belongs in the log, which is the only place it helps. */
    private static final String UNEXPECTED_MESSAGE = "the request failed; the server log has the reason";

    @ExceptionHandler({
        AgentAlreadyEnrolledException.class,
        AgentNameAlreadyTakenException.class,
        LoginNameAlreadyTakenException.class
    })
    ResponseEntity<ErrorView> nameAlreadyTaken(RuntimeException e) {
        // 409, not 401 and not 500: the code was good, the caller is entitled to ask, and the answer is that
        // this machine is already managed. A raw unique-violation would have made it a 500 and buried the one
        // actionable fact -- revoke the old row first.
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }

    /**
     * 503 rather than 404: the agent row may exist and still not answer, and the difference between
     * "never enrolled" and "enrolled but offline" is exactly what an attacker probing the fleet wants.
     *
     * <p>Wording covers commands and transfers alike, because one exception type means one thing here: the
     * machine was asked and did not respond.
     */

    /**
     * Three ceilings mean the same thing to the person uploading: the container's limit fires while reading the
     * request, the spool's fires while copying it, and the second is derived from the first in
     * {@code application.yml}. Answering one as 413 and the other as 500 would make the pair look like two
     * different failures, so both say 413 with the byte limit in the body.
     */
    @ExceptionHandler({UploadTooLargeException.class, MaxUploadSizeExceededException.class})
    public ResponseEntity<ErrorView> tooLarge(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(new ErrorView(e.getMessage(), "UPLOAD_TOO_LARGE"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorView> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new ErrorView(e.getMessage(), "INVALID_REQUEST"));
    }

    /**
     * The two ways a request can arrive at the right path with the wrong shape. Neither reaches a controller,
     * and a bare 405 / 415 says nothing about what to do differently; a body exists to say that, and these
     * two can, so they do.
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ErrorView> wrongMethod(HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(new ErrorView(
                        e.getMethod() + " is not the method this route takes; it takes "
                                + join(e.getSupportedHttpMethods().stream()
                                        .map(Object::toString)
                                        .sorted()
                                        .toList()),
                        "WRONG_METHOD"));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ErrorView> wrongContentType(HttpMediaTypeNotSupportedException e) {
        String sent = e.getContentType() == null
                ? "no content type"
                : bounded(e.getContentType().toString());
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(new ErrorView(
                        sent + " is not a content type this route reads; it reads "
                                + join(e.getSupportedMediaTypes().stream()
                                        .map(Object::toString)
                                        .toList()),
                        "WRONG_CONTENT_TYPE"));
    }

    private static String join(List<String> values) {
        return values.isEmpty() ? "something else" : String.join(" or ", values);
    }

    /**
     * A required query parameter that was not sent at all. The same class of mistake on a value the route
     * could read answers in this project's own shape, and nobody should get less for leaving one out than for
     * getting one wrong.
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<ErrorView> missingParameter(MissingServletRequestParameterException e) {
        return ResponseEntity.badRequest()
                .body(new ErrorView(e.getParameterName() + " is required", "MISSING_PARAMETER"));
    }

    /** The multipart analogue: the file part is itself a required piece of the request. */
    @ExceptionHandler(MissingServletRequestPartException.class)
    ResponseEntity<ErrorView> missingPart(MissingServletRequestPartException e) {
        return ResponseEntity.badRequest().body(new ErrorView(e.getRequestPartName() + " is required", "MISSING_PART"));
    }

    /**
     * A request parameter whose text could not be read as the type the route asks for. This needs its own
     * handler rather than falling through to the one above, because the JDK's message is the one thing that
     * cannot help here: {@code For input string: "many"} names the value and not the parameter, and a route
     * with three numeric parameters cannot tell an operator which one they broke.
     *
     * <p>The value is echoed — it is what the person at the other end needs to see — after being cut to 40
     * characters and stripped of control characters. A status body is rendered by whatever tool made the
     * request, and everything in a query string came from the caller.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorView> malformedParameter(MethodArgumentTypeMismatchException e) {
        return ResponseEntity.badRequest()
                .body(new ErrorView(
                        e.getName() + " must be " + expectedForm(e.getRequiredType()) + ", got "
                                + bounded(e.getValue()),
                        "MALFORMED_PARAMETER"));
    }

    /**
     * The wording is chosen per target type because the delivery has both kinds: the ceilings and page sizes
     * are numbers, {@code replace} is a boolean. Anything else names its own type rather than being given a
     * sentence it did not ask for.
     */
    private static String expectedForm(Class<?> type) {
        if (type == boolean.class || type == Boolean.class) {
            return "true or false";
        }
        if (type == int.class
                || type == long.class
                || type == short.class
                || type == byte.class
                || type == double.class
                || type == float.class
                || (type != null && Number.class.isAssignableFrom(type))) {
            return "a number";
        }
        return type == null ? "a value" : "a " + type.getSimpleName().toLowerCase(Locale.ROOT);
    }

    private static String bounded(Object value) {
        String text = String.valueOf(value);
        if (text.length() > 40) {
            text = text.substring(0, 40) + "...";
        }
        return text.replaceAll("\\p{Cntrl}", " ");
    }

    /**
     * A body the converter could not turn into a request: one flat sentence for every reason tells a caller
     * nothing about what to change.
     *
     * <p>Only sentences this codebase wrote are allowed through. A request record's own validation throws an
     * {@link IllegalArgumentException} ("agentVersion must be at most 32 characters, got 40"), and that is both
     * useful and safe because the author chose its words. Jackson's own message is not: it names the class it
     * was building, and this handler also answers the one route a machine can call before it is anybody, so
     * internal type names would be handed out pre-authentication. A malformed body sometimes carries such a
     * sentence in its cause chain and sometimes a {@code StreamReadException} or
     * {@code MismatchedInputException}; the fallbacks below cover those two shapes without quoting either.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorView> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(new ErrorView(whyUnreadable(e), "UNREADABLE_BODY"));
    }

    /** The sentence a caller of {@link #unreadable} gets: ours if present, otherwise the shape we expected. */
    private static String whyUnreadable(HttpMessageNotReadableException e) {
        for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof IllegalArgumentException authored && authored.getMessage() != null) {
                // Bounded so a future message that does quote input cannot become a kilobyte of response, and
                // stripped of control characters for the same reason the parameter refusals are.
                String text = authored.getMessage().replaceAll("\\p{Cntrl}", " ");
                return text.length() <= 160 ? text : text.substring(0, 160) + "...";
            }
        }
        for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
            if (cause.getClass().getSimpleName().equals("StreamReadException")) {
                return "the body is not JSON this endpoint can read";
            }
        }
        return "the body must be a JSON object with the fields this route names";
    }

    /**
     * An unknown path under {@code /api/} has neither a controller nor a static resource behind it: the
     * shell resolver deliberately returns nothing for those paths. Left alone the answer is whatever the
     * container chose to render - Boot's own document in a real process, an empty body in MockMvc - and
     * both break the one error shape the rest of this class writes. A 404 from here carries the same two
     * fields, so a client can branch on {@code UNKNOWN_PATH} instead of parsing a page it never asked for.
     *
     * <p>Fully qualified exception types keep this handler independent of new imports, and the catch-all
     * handler is last so no branch above can be swallowed by it.
     */
    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ErrorView> unknownApiPath() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView("no such API route", "UNKNOWN_PATH"));
    }

    /**
     * A registry id or host the caller's tenant does not have, a pull that named a host nobody recorded, or an
     * exec session outside this instance's tenant/machine/container scope. 404 with the same code as every other
     * absent object: the next step is to check the name, and a session belonging to somebody else must not be
     * distinguishable from one that never existed.
     */
    @ExceptionHandler({
        AlertChannelNotFoundException.class,
        AlertRuleNotFoundException.class,
        AlertDeliveryNotFoundException.class,
        DockerRegistryNotFoundException.class,
        GitRepositoryNotFoundException.class,
        BuildConfigNotFoundException.class,
        BuildRunNotFoundException.class,
        CommandRunNotFoundException.class,
        CommandBatchNotFoundException.class,
        BuildReleaseNotFoundException.class,
        DockerPullNotFoundException.class,
        DockerExecNotFoundException.class,
        RoleNotFoundException.class,
        RowScopeDeniedException.class,
        PlatformAdminUserNotFoundException.class,
        ServiceNotFoundException.class,
        AiCatalogException.class
    })
    ResponseEntity<ErrorView> registryNotFound(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(e.getMessage(), "NOT_FOUND"));
    }

    /** The host is the handle, so a second row for it is a name clash, answered like the other ones. */
    @ExceptionHandler({
        AlertChannelTakenException.class,
        AlertRuleTakenException.class,
        DockerRegistryTakenException.class,
        GitRepositoryTakenException.class,
        BuildConfigNameTakenException.class,
        BuildRepositoryInUseException.class,
        ServiceNameTakenException.class,
        AiCatalogConflictException.class
    })
    ResponseEntity<ErrorView> registryTaken(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }

    /**
     * A build configuration edit that lost its optimistic race: the row moved between the caller's read and
     * this write. 409 with the re-read instruction in the message - the same situation the script editor
     * answers, and the same one an operator can act on by reloading.
     */
    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<ErrorView> lostConfigRace(IllegalStateException e) {
        if (e.getMessage() == null || !e.getMessage().contains("re-read and try again")) {
            throw e;
        }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }

    /**
     * A controller that answers with a bare declared status - the OIDC routes do, for the states that are
     * neither a domain refusal nor a bug: not configured, not signed in, issuer unreachable. Spring would
     * honour such a status on its own, but this advice runs ahead of Spring's own resolver, and the handler
     * below used to swallow every one of them into a 500 INTERNAL_ERROR - the one status none of them
     * meant, and the one docs/API.md had already promised differently. The body keeps the single error
     * shape, and the code keeps the caller's branching on something stable.
     */
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ErrorView> declaredStatus(ResponseStatusException e) {
        HttpStatus status = HttpStatus.resolve(e.getStatusCode().value());
        // A declared status may repeat its reason when the reason is about the upstream (the SSO statuses)
        // or about the request. A server status that names no upstream is a bug, and its reason can be a
        // wrapped SQL message; it gets the catch-all's sentence instead of the caller-supplied prose.
        if (status == null || (status.is5xxServerError() && "INTERNAL_ERROR".equals(codeFor(status)))) {
            log.error("unhandled request failure " + AdviceSupport.requestLine(), e);
            return ResponseEntity.status(status == null ? HttpStatus.INTERNAL_SERVER_ERROR : status)
                    .body(new ErrorView(UNEXPECTED_MESSAGE, "INTERNAL_ERROR"));
        }
        String reason = e.getReason() == null ? "the request was refused with status " + status.value() : e.getReason();
        return ResponseEntity.status(status).body(new ErrorView(reason, codeFor(status)));
    }

    /** The stable code a declared status carries, so a client branches on the same vocabulary as every other refusal here. */
    private static String codeFor(HttpStatus status) {
        if (status == HttpStatus.NOT_FOUND) {
            return "NOT_FOUND";
        }
        if (status == HttpStatus.UNAUTHORIZED) {
            return "NOT_SIGNED_IN";
        }
        if (status == HttpStatus.FORBIDDEN) {
            return "FORBIDDEN";
        }
        // The upstream-refusals this codebase declares are the SSO ones; other 5xx statuses are a bug and
        // read as one.
        if (status == HttpStatus.SERVICE_UNAVAILABLE
                || status == HttpStatus.BAD_GATEWAY
                || status == HttpStatus.GATEWAY_TIMEOUT) {
            return "SSO_UNAVAILABLE";
        }
        return status.is5xxServerError() ? "INTERNAL_ERROR" : "INVALID_REQUEST";
    }

    /**
     * The last handler, and the reason the contract's "one error shape" is true even for a bug: an exception no
     * branch above recognises used to fall through to Boot's own error page, which is HTML in a JSON client and
     * carries a stack-trace-shaped body in some profiles. The caller gets one sentence and a code; the stack
     * goes to the log, which is the only place it helps anybody.
     */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorView> unexpected(Exception e) {
        log.error("unhandled request failure " + AdviceSupport.requestLine(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ErrorView(UNEXPECTED_MESSAGE, "INTERNAL_ERROR"));
    }
}
