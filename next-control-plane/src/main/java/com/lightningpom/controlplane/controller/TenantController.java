package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.security.OperatorAuthenticationProvider;
import com.lightningpom.controlplane.security.TenantSelfServePolicy;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.SessionTokens;
import com.lightningpom.core.usecase.CreateTenantUseCase;
import com.lightningpom.core.usecase.GrantMembershipUseCase;
import com.lightningpom.core.usecase.ListFormerTenantMembersUseCase;
import com.lightningpom.core.usecase.ListOwnTenantsUseCase;
import com.lightningpom.core.usecase.ListTenantMembersUseCase;
import com.lightningpom.core.usecase.RevokeMembershipUseCase;
import com.lightningpom.core.usecase.SelectTenantUseCase;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Where a signed-in person stands.
 *
 * <p>Two endpoints and no new authority. The list is the caller's own memberships — the only tenant list this
 * API will produce for anybody (see {@code ListOwnTenantsUseCase}) — and the switch re-reads the target
 * tenant's roles for the <em>same</em> person the session already proved.
 *
 * <p>The switch rewrites the security context the same way the login endpoint built it, and saves it through
 * the same repository. Re-implementing that in a session attribute of its own would mean the delivery has two
 * answers to "who is this request", and the second one is always the one that is stale: every use case takes
 * its tenant from the Principal, so a tenant stored somewhere else is a tenant nobody enforces.
 */
@RestController
@RequestMapping(path = "/api/v1/tenants", produces = MediaType.APPLICATION_JSON_VALUE)
public class TenantController {

    private final CreateTenantUseCase createTenant;
    private final ListOwnTenantsUseCase listOwnTenants;
    private final SelectTenantUseCase selectTenant;
    private final GrantMembershipUseCase grantMembership;
    private final RevokeMembershipUseCase revokeMembership;
    private final ListTenantMembersUseCase listMembers;
    private final ListFormerTenantMembersUseCase listFormerMembers;
    private final SecurityContextRepository securityContextRepository;
    private final SessionRegistry sessions;
    private final TenantSelfServePolicy selfServe;

    private final Clock clock;

    public TenantController(
            CreateTenantUseCase createTenant,
            ListOwnTenantsUseCase listOwnTenants,
            TenantSelfServePolicy selfServe,
            SelectTenantUseCase selectTenant,
            GrantMembershipUseCase grantMembership,
            RevokeMembershipUseCase revokeMembership,
            ListTenantMembersUseCase listMembers,
            ListFormerTenantMembersUseCase listFormerMembers,
            SecurityContextRepository securityContextRepository,
            SessionRegistry sessions,
            Clock clock) {
        this.createTenant = createTenant;
        this.listOwnTenants = listOwnTenants;
        this.selfServe = selfServe;
        this.selectTenant = selectTenant;
        this.grantMembership = grantMembership;
        this.revokeMembership = revokeMembership;
        this.listMembers = listMembers;
        this.listFormerMembers = listFormerMembers;
        this.securityContextRepository = securityContextRepository;
        this.sessions = sessions;
        this.clock = clock;
    }

    /**
     * Newest-per-tenant is not the question here; the person wants the whole list, and it is bounded by how
     * many tenants an account has ever been added to.
     *
     * <p>This is the one surface that answers what a tenant is called. The name comes from the registry through
     * the use case, row by row of the caller's own memberships, and a tenant the registry has no row for - the
     * bootstrapped one - answers with {@code displayName: null} rather than a stand-in, so "nobody ever named
     * this" stays visible instead of turning into a label nobody wrote.
     */
    @GetMapping
    public PageResult<TenantOption> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size,
            @RequestParam(name = "q", required = false) String query) {
        return listOwnTenants
                .page(caller, PageRequest.of(current, size), query == null ? "" : query.trim())
                .map(listing -> TenantOption.of(listing, caller.tenant()));
    }

    /**
     * Changes what this session can reach, so the session id changes with it — the same guard the login path
     * uses against session fixation. A switch that kept the old id would leave a request able to present an id
     * issued before the person had any power in this tenant.
     */
    @PostMapping(path = "/select", consumes = MediaType.APPLICATION_JSON_VALUE)
    public TenantView select(
            @AuthenticationPrincipal Principal caller,
            @RequestBody SelectRequest body,
            HttpServletRequest request,
            HttpServletResponse response) {
        Instant now = clock.instant();
        Principal moved = selectTenant.select(caller, body.tenantId(), now);
        // The registry row follows the session into the tenant it now stands in. The token is unchanged across
        // changeSessionId, which is why this is a move rather than a rekey.
        Object token = request.getSession().getAttribute(SessionTokens.ATTRIBUTE);
        if (token instanceof String raw && !raw.isBlank()) {
            sessions.move(SessionTokens.digestOf(raw), moved.tenant(), now);
        }
        request.changeSessionId();

        Authentication authenticated = UsernamePasswordAuthenticationToken.authenticated(
                moved, null, OperatorAuthenticationProvider.authorities(moved.roles()));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authenticated);
        securityContextRepository.saveContext(context, request, response);
        SecurityContextHolder.getContext().setAuthentication(authenticated);

        return new TenantView(
                moved.tenant().toString(),
                moved.roles().stream().map(Enum::name).sorted().toList(),
                true);
    }

    /**
     * Founding a tenant does not move this session anywhere: the caller stays where they were and now has a
     * second place to go. Keeping those two acts apart is what makes the audit trail readable — one event says
     * a tenant came into existence, the other says somebody decided to act inside it.
     */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public TenantView create(@AuthenticationPrincipal Principal caller, @RequestBody CreateTenantRequest body) {
        // The self-service door checks its switch and ceiling before the use case runs; the platform channel
        // ({@code /api/v1/platform/tenants}) founds tenants without either limit.
        selfServe.assertAllowed(caller);
        TenantId created = createTenant.create(caller, body.displayName(), clock.instant());
        return new TenantView(created.toString(), List.of(Role.OWNER.name()), false);
    }

    /** Whether the rail may offer tenant creation at all: switch on, ceiling unmet. */
    @GetMapping(path = "/self-serve")
    public TenantSelfServeView selfServe(@AuthenticationPrincipal Principal caller) {
        TenantSelfServePolicy.SelfServeView view = selfServe.view(caller);
        return new TenantSelfServeView(view.enabled(), view.maxCount(), view.tenantCount(), view.blocked());
    }

    public record TenantSelfServeView(boolean enabled, long maxCount, int tenantCount, boolean blocked) {}

    public record CreateTenantRequest(String displayName) {}

    /**
     * Who holds a role in the tenant this session is standing in, ordered by login name so two reloads look
     * the same. This is where the ids that {@code /members} and its revoke twin ask for come from — before it,
     * those two endpoints could only be called with a value kept from an earlier response.
     *
     * <p>An empty tenant answers with an empty list rather than a 404, for the same reason the transfer list
     * does: "nobody here yet" is a fact about the tenant, not a statement that the tenant is unknown.
     */
    @GetMapping(path = "/members")
    public PageResult<MemberView> members(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return listMembers
                .page(caller, PageRequest.of(current, size))
                .map(member -> new MemberView(
                        member.userId().toString(),
                        member.loginName(),
                        member.displayName(),
                        member.roles().stream().map(Enum::name).sorted().toList(),
                        member.status().name(),
                        member.passwordChangeRequired(),
                        member.mfaEnrolled()));
    }

    public record MemberView(
            String id,
            String loginName,
            String displayName,
            List<String> roles,
            String status,
            boolean passwordChangeRequired,
            boolean mfaEnrolled) {}

    /**
     * Who this tenant removed and has not brought back — the id source that {@code /members} cannot be, because
     * a person whose last role was revoked is by definition not in the roster any more.
     *
     * <p>Read from this tenant's own audit chain rather than from the account table: the delivery refuses to
     * answer "is that a person?" about accounts a tenant does not contain, and this route needs no such answer —
     * it can only name people this tenant removed with its own hands, from a trail the caller is already entitled
     * to read. See {@code ListFormerTenantMembersUseCase} for why that choice has a shape and two limits.
     *
     * <p>An envelope rather than a bare array, for one reason: {@code complete=false} means the walk stopped at
     * its cap, and a list that cannot say so would read as "nobody else was ever removed here". {@code /audit}
     * already answers in an envelope for the same reason.
     *
     * <p>The id here is the one {@code POST /api/v1/tenants/members} takes, which is the whole point: granting a
     * role back has always worked, the operator just had nothing to copy the id from.
     */
    @GetMapping(path = "/members/former")
    public FormerMembersView formerMembers(@AuthenticationPrincipal Principal caller) {
        ListFormerTenantMembersUseCase.FormerReading reading = listFormerMembers.list(caller);
        return new FormerMembersView(
                reading.members().stream()
                        .map(member -> new FormerMemberView(
                                member.userId().toString(),
                                member.loginName(),
                                member.displayName(),
                                member.removedAtSeq(),
                                member.removedAt().toEpochMilli()))
                        .toList(),
                reading.complete(),
                reading.eventsRead());
    }

    public record FormerMemberView(
            String id, String loginName, String displayName, long removedAtSeq, long removedAtEpochMillis) {}

    public record FormerMembersView(List<FormerMemberView> members, boolean complete, long eventsRead) {}

    /**
     * Adds a person to the tenant this session stands in. There is no tenant in the path on purpose: the
     * tenant a grant applies to is the caller's current one, and an endpoint that took it from the URL would
     * be a second, unenforced answer to "which tenant is this request about".
     */
    @PostMapping(path = "/members", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void addMember(@AuthenticationPrincipal Principal caller, @RequestBody AddMemberRequest body) {
        grantMembership.grant(caller, body.userId(), body.loginName(), body.roleSet(), clock.instant());
    }

    /**
     * Takes roles away inside the tenant this session stands in, with the tenant again coming from the session
     * rather than the path. Two answers this endpoint owes the reader: a refusal when the request would leave
     * the tenant with no owner at all is a 400 and not a 403, because the caller does hold the permission —
     * and 204 here means the store changed, not that a signed-in person lost anything. Roles live in the
     * {@code Principal} until that session logs in or switches tenants again.
     */
    @PostMapping(path = "/members/revoke", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeMember(@AuthenticationPrincipal Principal caller, @RequestBody MemberRequest body) {
        revokeMembership.revoke(caller, body.userId(), body.roleSet(), clock.instant());
    }

    public record MemberRequest(String userId, List<String> roles) {

        public MemberRequest {
            if (userId == null || userId.isBlank()) {
                throw new IllegalArgumentException("userId is required");
            }
        }

        public Set<Role> roleSet() {
            return rolesOf(roles);
        }
    }

    /**
     * Adding takes either an id or a login name, exactly one. The login name is the answer to a measured gap
     * (T163): an account that has never held a role in this tenant is invisible to every read this delivery
     * allows, and re-creating it fails on the globally unique login name. Revoking still takes an id only —
     * the roster already shows the id of everyone it can revoke.
     */
    public record AddMemberRequest(String userId, String loginName, List<String> roles) {

        public Set<Role> roleSet() {
            return rolesOf(roles);
        }
    }

    private static Set<Role> rolesOf(List<String> roles) {
        if (roles == null || roles.isEmpty()) {
            throw new IllegalArgumentException("roles must name at least one role");
        }
        return Set.copyOf(roles.stream().map(Role::parse).toList());
    }

    public record SelectRequest(String tenant) {

        public SelectRequest {
            if (tenant == null || tenant.isBlank()) {
                throw new IllegalArgumentException("tenant is required");
            }
        }

        public TenantId tenantId() {
            return TenantId.parse(tenant);
        }
    }

    public record TenantView(String tenant, List<String> roles, boolean current) {}

    /**
     * One row of the caller's own tenant list. {@code roles} is what this person could do there and
     * {@code current} is which row the session is standing in; {@code displayName} is what the registry has
     * recorded as the tenant's name, and null is the answer for a tenant that was never registered.
     */
    public record TenantOption(String tenant, String displayName, List<String> roles, boolean current, String status) {

        static TenantOption of(ListOwnTenantsUseCase.TenantListing listing, TenantId active) {
            var membership = listing.membership();
            return new TenantOption(
                    membership.tenant().toString(),
                    listing.displayName().orElse(null),
                    membership.roles().stream().map(Enum::name).sorted().toList(),
                    membership.tenant().equals(active),
                    listing.status().name());
        }
    }
}
